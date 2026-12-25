package com.dlz.lens.starter.task;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.capture.LensTasks;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.client.context.TraceCompletions;
import com.dlz.lens.protocol.model.TriggerType;
import com.dlz.lens.protocol.transport.TraceCompletion;
import org.junit.jupiter.api.Test;
import com.dlz.lens.starter.config.LensClientAutoConfiguration;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 后台任务采集测试：验证每次尝试隔离故事并恢复父上下文、定时任务即使无 Web 服务也可按需开启、仅被注解的同步处理器创建故事。
 */
class TaskCaptureTest {
    static class Sink extends ClientCaptureRuntime {
        final List<TraceCompletion> results = new ArrayList<>();
        Sink() { super(new CaptureConfig()); }
        @Override public void completeTrace(RuntimeTraceContext ctx, int status, Throwable failure) {
            results.add(TraceCompletions.from(ctx, status, failure, null, null));
        }
    }

    @Test void attemptsAreIsolatedAndRestoreTheParent() {
        try (Sink sink = new Sink()) {
            LensTasks tasks = new LensTasks(sink);
            AtomicInteger runs = new AtomicInteger();
            tasks.run(TriggerType.QUEUE, "queue", null, runs::incrementAndGet);
            assertTrue(sink.results.isEmpty());
            sink.start();
            RuntimeTraceContext parent = new RuntimeTraceContext();
            RuntimeTraceContext.bind(parent);
            try {
                IllegalStateException original = new IllegalStateException("test");
                assertSame(original, assertThrows(IllegalStateException.class, () ->
                    tasks.run(TriggerType.QUEUE, "queue", null, () -> {
                        runs.incrementAndGet();
                        throw original;
                    })));
                assertSame(parent, RuntimeTraceContext.get());
                tasks.run(TriggerType.QUEUE, "queue", null, runs::incrementAndGet);
                assertEquals(3, runs.get());
                assertEquals(2, sink.results.size());
                TraceCompletion failed = sink.results.get(0), retry = sink.results.get(1);
                assertNotEquals(failed.getStoryInstanceId(), retry.getStoryInstanceId());
                assertEquals(parent.getTraceId(), failed.getTraceId());
                assertEquals(parent.getTraceId(), retry.getTraceId());
                assertEquals("IllegalStateException", failed.getErrorType());
                assertNull(retry.getErrorType());
                assertEquals(TriggerType.QUEUE, retry.getTriggerType());
                assertEquals(0, retry.getHttpStatus());
                assertNull(retry.getRequestMethod());
            } finally { RuntimeTraceContext.unbind(); }
        }
    }

    @EnableScheduling
    static class Scheduling {}

    public static class PeriodicJob {
        private final LinkedBlockingQueue<String> observations = new LinkedBlockingQueue<>();
        @Scheduled(fixedDelay = 60000)
        public void poll() {
            RuntimeTraceContext current = RuntimeTraceContext.get();
            observations.offer(current == null ? "NONE" : current.getTriggerType().name());
        }
        public String observation() throws InterruptedException {
            return observations.poll(5, TimeUnit.SECONDS);
        }
    }

    @Test void scheduledInvocationIsOptInEvenWithoutAWebServer() {
        try (Sink sink = new Sink()) {
            sink.start();
            ApplicationContextRunner runner = new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, LensClientAutoConfiguration.class))
                    .withPropertyValues("dlz.lens.enabled=true")
                    .withUserConfiguration(Scheduling.class)
                    .withBean(PeriodicJob.class)
                    .withBean("testTasks", LensTasks.class, () -> new LensTasks(sink), bean -> bean.setPrimary(true));
            runner.run(context -> assertEquals("NONE", context.getBean(PeriodicJob.class).observation()));
            runner.withPropertyValues("dlz.lens.tasks.enabled=true").run(context ->
                    assertEquals("SCHEDULED", context.getBean(PeriodicJob.class).observation()));
        }
    }

    public static class Jobs {
        @Scheduled(fixedDelay = 1000) public void scan() {}
        @EventListener public void notifyChange(String ignored) {}
        public void helper() {}
    }

    @Test void onlyAnnotatedSynchronousHandlersCreateRuns() {
        try (Sink sink = new Sink()) {
            sink.start();
            DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
            factory.registerSingleton("tasks", new LensTasks(sink));
            ProxyFactory proxy = new ProxyFactory(new Jobs());
            proxy.addAdvisor(new BackgroundTaskAdvisor(factory.getBeanProvider(LensTasks.class)));
            Jobs jobs = (Jobs) proxy.getProxy();
            jobs.scan();
            jobs.notifyChange("message content must never appear in names");
            jobs.helper();
            assertNull(RuntimeTraceContext.get());
            assertEquals(2, sink.results.size());
            assertEquals(TriggerType.SCHEDULED, sink.results.get(0).getTriggerType());
            assertEquals(TriggerType.EVENT, sink.results.get(1).getTriggerType());
            assertEquals("/task/" + Jobs.class.getName() + ".notifyChange", sink.results.get(1).getRouteTemplate());
        }
    }
}
