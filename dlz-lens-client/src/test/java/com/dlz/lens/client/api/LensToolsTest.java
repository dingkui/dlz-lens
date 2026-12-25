package com.dlz.lens.client.api;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 手动埋点工具测试：验证无运行时时的空实现行为，以及步骤共享 traceId、属性受限且不记录凭据。
 */
class LensToolsTest {
    @Test void unavailableCollectorIsAnInertFacade() {
        LensTools tools = new LensTools(() -> { throw new IllegalStateException("unavailable"); });
        Runnable work = () -> {};
        assertSame(work, tools.wrap(work));
        assertDoesNotThrow(() -> { try (LensTools.Step step = tools.step("checkout")) { step.attribute("stage", "pay").failed(new Exception()); } });
    }
    @Test void stepsShareTraceAndBoundAttributesWithoutCredentials() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig()); collector.start();
        RuntimeTraceContext.bind(new RuntimeTraceContext("manual-trace"));
        try {
            LensTools tools = new LensTools(() -> collector);
            try (LensTools.Step step = tools.step("checkout")) {
                step.attribute("stage", "pay").attribute("token", "private");
                for (int i=0; i<30; i++) step.attribute("category"+i, "test");
            }
            long deadline=System.currentTimeMillis()+3000;
            while(collector.getEvidence().getLatest(10).isEmpty() && System.currentTimeMillis()<deadline) Thread.sleep(10);
            com.dlz.lens.protocol.plugin.CaptureRecord record=collector.getEvidence().getLatest(10).get(0);
            assertEquals("manual-trace",record.getTraceId()); assertEquals("BUSINESS_STEP",record.getOperationType());
            assertTrue(record.getTags().size()<=16); assertFalse(record.getTags().toString().contains("private"));
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }
}
