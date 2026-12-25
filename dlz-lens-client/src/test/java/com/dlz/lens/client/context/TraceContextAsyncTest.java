package com.dlz.lens.client.context;

import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 追踪上下文异步传播测试：验证 wrap(Runnable/Callable) 将 traceId 传播到异步线程、replay 恢复快照字段、无上下文返回原任务、执行后解除绑定、恢复工作线程已有上下文、并行异步分支共享同一序号生成器。
 */
class TraceContextAsyncTest {

    @Test
    void wrapPropagatesTraceIdToAsyncThread() throws Exception {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        ctx.setRequestUrl("/api/orders");
        ctx.setRequestMethod("GET");
        RuntimeTraceContext.bind(ctx);
        String parentTraceId = ctx.getTraceId();
        try {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<String> future = pool.submit(RuntimeTraceContext.wrap(() -> {
                    RuntimeTraceContext child = RuntimeTraceContext.get();
                    return child != null ? child.getTraceId() : null;
                }));
                assertEquals(parentTraceId, future.get(5, TimeUnit.SECONDS));
            } finally {
                pool.shutdownNow();
            }
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    @Test
    void wrapCallablePropagatesTraceId() throws Exception {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        RuntimeTraceContext.bind(ctx);
        String parentTraceId = ctx.getTraceId();
        try {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<String> future = pool.submit(RuntimeTraceContext.wrap(() -> {
                    RuntimeTraceContext c = RuntimeTraceContext.get();
                    return c != null ? c.getTraceId() : null;
                }));
                assertEquals(parentTraceId, future.get(5, TimeUnit.SECONDS));
            } finally {
                pool.shutdownNow();
            }
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    @Test
    void replayRestoresSnapshotFields() {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        ctx.setRequestUrl("/api/orders");
        ctx.setRequestMethod("GET");
        ctx.nextSeq();
        ctx.nextSeq();
        RuntimeTraceContext.bind(ctx);
        RuntimeTraceContext.TraceSnapshot snapshot;
        try {
            snapshot = RuntimeTraceContext.capture();
        } finally {
            RuntimeTraceContext.unbind();
        }

        RuntimeTraceContext.replay(snapshot);
        try {
            RuntimeTraceContext replayed = RuntimeTraceContext.get();
            assertNotNull(replayed);
            assertEquals(ctx.getTraceId(), replayed.getTraceId());
            assertEquals("/api/orders", replayed.getRequestUrl());
            assertEquals("GET", replayed.getRequestMethod());
            assertEquals(2, replayed.getSeq().get());
        } finally {
            RuntimeTraceContext.unbind();
            snapshot.complete();
        }
    }

    @Test
    void wrapWithoutContextReturnsSameTask() {
        RuntimeTraceContext.unbind();
        Runnable task = () -> { };
        assertSame(task, RuntimeTraceContext.wrap(task));
    }

    @Test
    void wrapUnbindsAfterExecution() throws Exception {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        RuntimeTraceContext.bind(ctx);
        try {
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                pool.submit(RuntimeTraceContext.wrap(() -> {
                    assertNotNull(RuntimeTraceContext.get());
                })).get(5, TimeUnit.SECONDS);

                // 同一线程执行下一个任务，应已解绑，无上下文泄漏
                Boolean leaked = pool.submit(() -> RuntimeTraceContext.get() == null).get(5, TimeUnit.SECONDS);
                assertTrue(leaked);
            } finally {
                pool.shutdownNow();
            }
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    @Test
    void wrapRestoresExistingWorkerContext() throws Exception {
        RuntimeTraceContext parent = new RuntimeTraceContext("parent-trace");
        RuntimeTraceContext worker = new RuntimeTraceContext("worker-trace");
        RuntimeTraceContext.bind(parent);
        Runnable wrapped;
        try {
            wrapped = RuntimeTraceContext.wrap(() -> assertEquals("parent-trace", RuntimeTraceContext.currentTraceId()));
        } finally {
            RuntimeTraceContext.unbind();
        }

        RuntimeTraceContext.bind(worker);
        try {
            wrapped.run();
            assertSame(worker, RuntimeTraceContext.get());
            assertEquals("worker-trace", RuntimeTraceContext.currentTraceId());
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    @Test
    void parallelAsyncBranchesShareOneSequenceGenerator() throws Exception {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        RuntimeTraceContext.bind(ctx);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                futures.add(pool.submit(RuntimeTraceContext.wrap(() -> RuntimeTraceContext.get().nextSeq())));
            }
            Set<Integer> values = new HashSet<>();
            for (Future<Integer> future : futures) {
                values.add(future.get(5, TimeUnit.SECONDS));
            }
            assertEquals(20, values.size());
            assertEquals(20, ctx.getSeq().get());
            assertEquals(0, ctx.getActiveAsyncCount());
        } finally {
            pool.shutdownNow();
            RuntimeTraceContext.unbind();
        }
    }
}
