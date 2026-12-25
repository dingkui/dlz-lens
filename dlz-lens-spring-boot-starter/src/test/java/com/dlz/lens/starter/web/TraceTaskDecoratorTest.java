package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 线程池上下文装饰器测试：验证 trace 传播到工作线程并在结束后清理。
 */
class TraceTaskDecoratorTest {

    @Test
    void propagatesTraceAndCleansWorkerThread() throws Exception {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setTaskDecorator(new TraceTaskDecorator());
        executor.initialize();

        RuntimeTraceContext.bind(new RuntimeTraceContext("async-trace"));
        try {
            Future<String> traced = executor.submit(RuntimeTraceContext::currentTraceId);
            assertEquals("async-trace", traced.get(5, TimeUnit.SECONDS));
        } finally {
            RuntimeTraceContext.unbind();
        }

        Future<String> clean = executor.submit(RuntimeTraceContext::currentTraceId);
        assertNull(clean.get(5, TimeUnit.SECONDS));
        executor.shutdown();
    }
}
