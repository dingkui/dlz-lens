package com.dlz.lens.admin.workspace;
import com.dlz.lens.protocol.transport.EventBatch;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.*;

/**
 * 客户端状态存储测试：验证不同启动标识相互隔离、拒绝更旧报告并标记重放为陈旧。
 */
class ClientStatusStoreTest {
    @Test void isolatesBootsRejectsOlderReportsAndMarksReplayStale() {
        AtomicLong now=new AtomicLong(1000000);ClientStatusStore store=new ClientStatusStore(now::get);
        EventBatch batch=new EventBatch();batch.setAppName("orders");batch.setInstanceId("one");batch.setBootId("boot-1");
        batch.setStatusObservedAt(now.get());batch.setIntegrations(Map.of("jdbc","ENABLED"));store.accept(batch);
        batch.setStatusObservedAt(now.get()-1);batch.setIntegrations(Map.of("jdbc","NO_INSTANCE"));store.accept(batch);
        assertThat(store.snapshot().get(0).get("integrations").toString()).contains("ENABLED").doesNotContain("NO_INSTANCE");
        assertThat(store.snapshot().get(0)).containsEntry("stale",false);
        batch.setBootId("boot-2");store.accept(batch);assertThat(store.snapshot()).hasSize(2);
        now.addAndGet(90001);assertThat(store.snapshot().get(0)).containsEntry("stale",true);
        batch.setBootId("offline-replay");store.accept(batch);
        assertThat(store.snapshot().get(2)).containsEntry("stale",true);
    }
}
