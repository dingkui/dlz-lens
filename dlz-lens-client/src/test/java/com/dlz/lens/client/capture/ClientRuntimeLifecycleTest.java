package com.dlz.lens.client.capture;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.client.transport.EventTransport;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.TraceCompletion;

import org.junit.jupiter.api.Test;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * 客户端运行时生命周期测试：验证插件上下文作用域恢复原上下文且分支只释放一次、投递阻塞不阻塞准入且队列溢出计入完成事实、完成事实等待异步分支以及关闭时未完成分支的标记、publish 失败不杀死后台线程并体现在请求完整性中。
 */
class ClientRuntimeLifecycleTest {
    @Test
    void pluginContextScopeRestoresExistingContextAndReleasesBranchOnce() {
        ClientCaptureRuntime runtime = new ClientCaptureRuntime(new CaptureConfig());
        RuntimeTraceContext parent = new RuntimeTraceContext("parent"),
                previous = new RuntimeTraceContext("previous");
        try {
            RuntimeTraceContext.bind(parent);
            com.dlz.lens.protocol.plugin.ContextSnapshot snapshot =
                    com.dlz.lens.protocol.plugin.CaptureContexts.capture();
            RuntimeTraceContext.bind(previous);
            com.dlz.lens.protocol.plugin.ContextScope scope =
                    com.dlz.lens.protocol.plugin.CaptureContexts.activate(snapshot);
            assertEquals(
                    parent.getStoryInstanceId(), RuntimeTraceContext.get().getStoryInstanceId());
            scope.close();
            scope.close();
            assertSame(previous, RuntimeTraceContext.get());
            assertEquals(0, parent.getActiveAsyncCount());
        } finally {
            RuntimeTraceContext.unbind();
            runtime.close();
        }
    }

    @Test
    void blockedDeliveryCannotBlockAdmissionAndQueueOverflowIsReportedOnCompletion()
            throws Exception {
        CaptureConfig config = new CaptureConfig();
        config.setQueueCapacity(2);
        config.setStackStrategy("NONE");
        ClientCaptureRuntime runtime = new ClientCaptureRuntime(config);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        LinkedBlockingQueue<TraceCompletion> completions = new LinkedBlockingQueue<>();
        AtomicBoolean transportClosed = new AtomicBoolean();
        runtime.setRemoteEventTransport(
                new EventTransport() {
                    public void publish(EventRecord record) {
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS))
                                throw new AssertionError("Test did not release transport");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }

                    public void complete(TraceCompletion completion) {
                        completions.add(completion);
                    }

                    public void close() {
                        transportClosed.set(true);
                    }
                });
        runtime.start();
        RuntimeTraceContext context = new RuntimeTraceContext("trace", "request");
        try {
            runtime.collect(record("first", context));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTimeoutPreemptively(
                    java.time.Duration.ofSeconds(1),
                    () -> {
                        runtime.collect(record("second", context));
                        runtime.collect(record("third", context));
                        runtime.collect(record("overflow", context));
                        runtime.completeTrace(context, 200, null);
                    });
            assertEquals(2, runtime.getQueueSize());
            assertEquals(1, runtime.getDroppedCount());
            release.countDown();
            runtime.close();
            TraceCompletion completion = completions.poll(5, TimeUnit.SECONDS);
            assertNotNull(completion);
            assertEquals(1, completion.getDroppedEventCount());
            assertTrue(transportClosed.get());
            assertEquals(0, runtime.getQueueSize());
            long accepted = runtime.getAcceptedCount();
            runtime.collect(new CaptureRecord());
            runtime.start();
            runtime.close();
            assertFalse(runtime.isStarted());
            assertEquals(accepted, runtime.getAcceptedCount());
        } finally {
            release.countDown();
            runtime.close();
        }
    }

    @Test
    void completionWaitsForAsyncBranchAndShutdownMarksUnfinishedBranches() throws Exception {
        CaptureConfig config = new CaptureConfig();
        config.setStoryAsyncTimeoutMs(5000);
        ClientCaptureRuntime runtime = new ClientCaptureRuntime(config);
        LinkedBlockingQueue<TraceCompletion> completions = new LinkedBlockingQueue<>();
        runtime.setRemoteEventTransport(
                new EventTransport() {
                    public void publish(EventRecord ignored) {}

                    public void complete(TraceCompletion completion) {
                        completions.add(completion);
                    }
                });
        runtime.start();
        try {
            RuntimeTraceContext context = new RuntimeTraceContext("trace", "async-request");
            RuntimeTraceContext.bind(context);
            RuntimeTraceContext.TraceSnapshot child = RuntimeTraceContext.capture();
            runtime.completeTrace(context, 200, null);
            assertNull(completions.poll(100, TimeUnit.MILLISECONDS));
            child.complete();
            TraceCompletion completion = completions.poll(5, TimeUnit.SECONDS);
            assertNotNull(completion);
            assertEquals(0, completion.getDroppedEventCount());
            RuntimeTraceContext.TraceSnapshot unfinished = RuntimeTraceContext.capture();
            runtime.completeTrace(context, 200, null);
            runtime.close();
            assertEquals(1, completions.take().getDroppedEventCount());
            unfinished.complete();
        } finally {
            RuntimeTraceContext.unbind();
            runtime.close();
        }
    }

    @Test
    void failedPublishDoesNotKillWorkerAndIsVisibleInRequestCompleteness() throws Exception {
        ClientCaptureRuntime runtime = new ClientCaptureRuntime(new CaptureConfig());
        AtomicInteger calls = new AtomicInteger(), failures = new AtomicInteger();
        LinkedBlockingQueue<TraceCompletion> completions = new LinkedBlockingQueue<>();
        runtime.setCaptureFailureListener(key -> failures.incrementAndGet());
        runtime.setRemoteEventTransport(
                new EventTransport() {
                    public void publish(EventRecord ignored) {
                        if (calls.incrementAndGet() == 1)
                            throw new IllegalStateException("injected");
                    }

                    public void complete(TraceCompletion completion) {
                        completions.add(completion);
                    }
                });
        runtime.start();
        try {
            RuntimeTraceContext context = new RuntimeTraceContext("trace", "failed-send");
            runtime.collect(record("one", context));
            runtime.collect(record("two", context));
            runtime.completeTrace(context, 200, null);
            TraceCompletion completion = completions.poll(5, TimeUnit.SECONDS);
            assertNotNull(completion);
            assertEquals(1, completion.getDroppedEventCount());
            assertEquals(2, calls.get());
            assertEquals(1, failures.get());
            assertTrue(runtime.isStarted());
        } finally {
            runtime.close();
        }
    }

    private CaptureRecord record(String id, RuntimeTraceContext context) {
        CaptureRecord record = new CaptureRecord();
        record.setId(id);
        record.setStoryInstanceId(context.getStoryInstanceId());
        return record;
    }
}
