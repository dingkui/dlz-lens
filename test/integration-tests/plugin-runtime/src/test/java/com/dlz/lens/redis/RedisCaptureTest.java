package com.dlz.lens.redis;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedisCaptureTest {
    @Test void blockingTimeoutIsNotCommandLatency() {
        CaptureRecord wait = RedisCommandEvidence.begin(collector(), "bLPop", new Object[]{2, new byte[][]{{1}}});
        assertTrue(wait.getTags().contains("REDIS_WAIT_MS=2000"));
        wait.setCostMs(2037);
        assertFalse(wait.exceedsSlowThreshold(100));
        wait.setCostMs(3000);
        assertTrue(wait.exceedsSlowThreshold(100));
        wait.setOperationType("GET");
        assertTrue(wait.exceedsSlowThreshold(100));
    }

    @Test void springDataPreservesResultsFailuresAndMasksKeys() throws Exception {
        RecordingRuntime collector = collector();
        RedisConnection nativeConnection = mock(RedisConnection.class);
        byte[] key = "customer:private-email@example.test".getBytes(StandardCharsets.UTF_8);
        byte[] value = "private-value".getBytes(StandardCharsets.UTF_8);
        when(nativeConnection.get(key)).thenReturn(value);
        IllegalStateException failure = new IllegalStateException("token=secret");
        when(nativeConnection.set(key, value)).thenThrow(failure);
        when(nativeConnection.stringCommands()).thenReturn(nativeConnection);
        RuntimeTraceContext context = new RuntimeTraceContext("redis-request"); RuntimeTraceContext.bind(context);
        try {
            RedisConnection connection = LensRedisConnection.wrap(nativeConnection, collector);
            assertSame(value, example.redis.RedisUseCase.lookup(connection, key));
            assertSame(value, connection.stringCommands().get(key));
            assertSame(failure, assertThrows(IllegalStateException.class, () -> connection.set(key, value)));
            connection.close();
            collector.completeTrace(context, 200, null);
            await(collector, 3);
            List<CaptureRecord> records = collector.getEvidence().getLatest(10);
            assertEquals(3, records.size());
            CaptureRecord first = records.stream().filter(r -> "GET".equals(r.getOperationType())).findFirst().get();
            assertEquals(ExecuteType.REDIS, first.getType());
            assertTrue(first.getSql().startsWith("GET"));
            assertFalse(first.getSql().contains("customer"));
            assertTrue(first.getRedisKeyFingerprint().matches("[0-9a-f]{64}"));
            for (CaptureRecord record : records) assertEquals(first.getRedisKeyFingerprint(), record.getRedisKeyFingerprint());
            assertEquals(context.getStoryInstanceId(), first.getStoryInstanceId());
            CaptureRecord caller = records.stream().filter(r -> r.getCaller() != null
                    && "example.redis.RedisUseCase".equals(r.getCaller().getClassName())).findFirst().get();
            assertEquals("lookup", caller.getCaller().getMethodName());
            CaptureRecord error = records.stream().filter(CaptureRecord::isError).findFirst().get();
            assertFalse(error.getErrorMessage().contains("secret"));
            verify(nativeConnection).close();
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void pipelineDoesNotInterpretQueuedNullAsAMiss() throws Exception {
        RecordingRuntime collector = collector(); RedisConnection delegate = mock(RedisConnection.class);
        when(delegate.isPipelined()).thenReturn(true);
        try {
            assertNull(LensRedisConnection.wrap(delegate, collector).get(new byte[]{1}));
            await(collector, 1);
            CaptureRecord record = collector.getEvidence().getLatest(1).get(0);
            assertTrue(record.isSuccess());
            assertTrue(record.getTags().contains("REDIS_QUEUED"));
        } finally { collector.stop(); }
    }

    @Test void factoryPostProcessorPreservesConcreteLettuceTypeAndAvoidsDoubleWrapping() throws Exception {
        RecordingRuntime collector = collector();
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory(); beans.registerSingleton("collector", collector);
        RedisConnection delegate = mock(RedisConnection.class);
        class LocalLettuceFactory extends LettuceConnectionFactory {
            @Override public RedisConnection getConnection() { return delegate; }
        }
        try {
            RedisConnectionFactoryBeanPostProcessor processor = new RedisConnectionFactoryBeanPostProcessor(beans.getBeanProvider(RecordingRuntime.class));
            Object wrapped = processor.postProcessAfterInitialization(new LocalLettuceFactory(), "redis");
            assertTrue(wrapped instanceof LettuceConnectionFactory);
            assertSame(wrapped, processor.postProcessAfterInitialization(wrapped, "redis"));
            ((RedisConnectionFactory) wrapped).getConnection().get(new byte[]{1});
            await(collector, 1);
        } finally { collector.stop(); }
    }

    @SuppressWarnings("unchecked") @Test void lettuceAsyncRetainsRequestUntilFutureFinishesAndReturnsOriginalFuture() throws Exception {
        RecordingRuntime collector = collector();
        StatefulRedisConnection<String, String> nativeConnection = mock(StatefulRedisConnection.class);
        RedisAsyncCommands<String, String> async = mock(RedisAsyncCommands.class);
        when(nativeConnection.async()).thenReturn(async);
        RedisFuture<String> redisFuture = mock(RedisFuture.class);
        CompletableFuture<String> completion = new CompletableFuture<>();
        when(redisFuture.whenComplete(any())).thenAnswer(invocation -> completion.whenComplete(invocation.getArgument(0)));
        when(async.get("private-key")).thenReturn(redisFuture);
        RuntimeTraceContext context = new RuntimeTraceContext("async-redis"); RuntimeTraceContext.bind(context);
        try {
            StatefulRedisConnection<String, String> wrapped = LensLettuce.wrap(nativeConnection, collector);
            assertSame(redisFuture, wrapped.async().get("private-key"));
            assertEquals(1, context.getActiveAsyncCount());
            collector.completeTrace(context, 200, null);
            completion.complete("secret-body");
            assertEquals(0, context.getActiveAsyncCount());
            await(collector, 1);
            CaptureRecord record = collector.getEvidence().getLatest(1).get(0);
            assertEquals(context.getStoryInstanceId(), record.getStoryInstanceId());
            assertFalse(record.getSql().contains("private-key"));
            assertTrue(collector.getEvidence().getTrace(context.getStoryInstanceId()).isBaselineEligible());
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @SuppressWarnings("unchecked") @Test void nativeSyncFailureIsRethrownAndRecordedOnce() throws Exception {
        RecordingRuntime collector = collector();
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        RedisCommands<String, String> sync = mock(RedisCommands.class); when(connection.sync()).thenReturn(sync);
        IllegalArgumentException failure = new IllegalArgumentException("unavailable"); when(sync.get("key")).thenThrow(failure);
        try {
            assertSame(failure, assertThrows(IllegalArgumentException.class, () -> LensLettuce.wrap(connection, collector).sync().get("key")));
            await(collector, 1);
            assertTrue(collector.getEvidence().getLatest(1).get(0).isError());
        } finally { collector.stop(); }
    }

    private RecordingRuntime collector() { RecordingRuntime collector = new RecordingRuntime(new CaptureConfig()); collector.start(); return collector; }
    private void await(RecordingRuntime collector, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (collector.getEvidence().size() < count && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(count, collector.getEvidence().size());
    }
}
