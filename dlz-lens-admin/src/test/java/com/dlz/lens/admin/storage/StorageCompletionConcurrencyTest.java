package com.dlz.lens.admin.storage;

import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.model.StoryCompleteness;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 存储完成与并发测试：验证远程丢失证据在消费端创建同一 Trace 时仍被保留，以及跨线程并发完成。
 */
class StorageCompletionConcurrencyTest {
    @Test
    void retainsRemoteLossEvidenceWhileConsumerCreatesTheSameTrace() throws Exception {
        InMemoryStorage storage = new InMemoryStorage(1, 600);
        ExecutorService consumer = Executors.newSingleThreadExecutor();
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<?> worker = consumer.submit(() -> {
                for (int i = 0; i < 500; i++) {
                    SqlRecord event = new SqlRecord(); event.setId("event-" + i);
                    event.setStoryInstanceId("story-" + i); event.setTraceId("trace-" + i);
                    event.setType(ExecuteType.SELECT); event.setSql("select id from orders");
                    cross(barrier); storage.record(event); cross(barrier);
                }
            });
            for (int i = 0; i < 500; i++) {
                String story = "story-" + i;
                cross(barrier);
                storage.markDroppedEvents(story, 2);
                storage.completeTrace(story, "/orders", "GET", 1, 2, 1, 200, null, null);
                cross(barrier);
                assertEquals(2, storage.getTrace(story).getDroppedEventCount());
                assertEquals(StoryCompleteness.PARTIAL, storage.getTrace(story).getCompleteness());
            }
            worker.get(10, TimeUnit.SECONDS);
        } finally { consumer.shutdownNow(); }
    }
    private static void cross(CyclicBarrier barrier) {
        try { barrier.await(10, TimeUnit.SECONDS); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }
}
