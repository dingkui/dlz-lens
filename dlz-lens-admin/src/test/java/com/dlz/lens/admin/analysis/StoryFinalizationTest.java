package com.dlz.lens.admin.analysis;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.protocol.transport.TraceCompletion;

import org.junit.jupiter.api.Test;

/**
 * 故事终结测试：验证客户端报告缺失异步证据时不会进入基线。
 */
class StoryFinalizationTest {
    @Test
    void clientReportedMissingAsyncEvidenceNeverEntersBaseline() {
        AdminEventProcessor processor = new AdminEventProcessor(new AdminProcessingConfig());
        processor.start();
        try {
            TraceCompletion c = new TraceCompletion();
            c.setStoryInstanceId("async");
            c.setTraceId("distributed");
            c.setHttpStatus(200);
            c.setRequestMethod("GET");
            c.setRequestUrl("/async");
            c.setDroppedEventCount(1);
            processor.completeTrace(c);
            assertNotNull(processor.getStorage().getTrace("async"));
            assertFalse(processor.getStorage().getTrace("async").isBaselineEligible());
            assertTrue(processor.getStoryEngine().getCatalog().getTypes().isEmpty());
            // A timed-out async branch can arrive after its request completion.
            com.dlz.lens.admin.model.SqlRecord late = new com.dlz.lens.admin.model.SqlRecord();
            late.setStoryInstanceId("async");
            late.setType(com.dlz.lens.protocol.model.ExecuteType.SELECT);
            late.setSql("select id from orders");
            processor.collect(late);
            processor.collect(late);
            assertEquals(1, processor.getStorage().getTrace("async").getRecords().size());
            assertTrue(processor.getStorage().getTrace("async").isEvidenceFinalized());
            assertFalse(processor.getStorage().getTrace("async").isBaselineEligible());
            assertTrue(processor.getStoryEngine().getCatalog().getTypes().isEmpty());
        } finally {
            processor.close();
        }
    }
}
