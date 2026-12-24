package com.dlz.lens.logback;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LensLogbackAppenderTest {
    private RecordingRuntime collector;
    private LensLogbackAppender appender;
    private Logger logger;

    @AfterEach
    void cleanup() {
        RuntimeTraceContext.unbind();
        if (logger != null && appender != null) logger.detachAppender(appender);
        if (appender != null) appender.stop();
        if (collector != null) collector.stop();
    }

    @Test
    void capturesTemplateOnlyInsideStoryAndAvoidsLensRecursion() throws Exception {
        CaptureConfig config = new CaptureConfig();
        config.setIncludePackages(java.util.Collections.singleton("com.dlz.lens.logback"));
        collector = new RecordingRuntime(config);
        collector.start();

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        logger = context.getLogger("example.business.OrderService");
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        appender = new LensLogbackAppender(collector, Level.WARN);
        appender.setContext(context);
        appender.start();
        logger.addAppender(appender);

        logger.warn("outside order {}", "secret-outside");
        RuntimeTraceContext.bind(new RuntimeTraceContext());
        logger.info("ignored info {}", "secret-info");
        logger.warn("order {} failed for {}", 42, "alice@example.com");

        waitForRecords(1);
        List<CaptureRecord> records = collector.getEvidence().getLatest(10);
        assertEquals(1, records.size());
        assertEquals(ExecuteType.LOG, records.get(0).getType());
        assertEquals("order {} failed for {}", records.get(0).getSql());
        assertFalse(records.get(0).getSql().contains("alice@example.com"));
        assertEquals("WARN", records.get(0).getOperationType());
    }

    private void waitForRecords(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2000;
        while (collector.getEvidence().size() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
    }
}
