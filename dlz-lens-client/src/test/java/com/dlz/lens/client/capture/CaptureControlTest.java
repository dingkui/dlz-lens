package com.dlz.lens.client.capture;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 采集策略与采样测试：覆盖 0 采样不采栈且不产生空基线、同一请求采样一致、定时采集过期后可恢复、请求中途暂停使证据标记为部分、ERROR_SLOW 仅保留有用完整栈、临时策略恢复、已选中请求不被中途改采样率拆分、异步未采样记录不出现、暂停中开始的请求恢复后不能成为完整基线等。
 */
class CaptureControlTest {
    @Test void zeroSamplingAvoidsStackAndDoesNotCreateEmptyBaseline() {
        CaptureConfig config = new CaptureConfig();
        config.setSampleRate(0);
        RecordingRuntime collector = new RecordingRuntime(config);
        collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("not-sampled");
        RuntimeTraceContext.bind(context);
        try {
            CaptureRecord record = collector.newRecord(ExecuteType.SELECT, "select 1");
            assertNull(record.getRawStackTrace());
            assertNull(record.getCaller());
            collector.finish(record, System.nanoTime(), true, null);
            collector.completeTrace(context, 200, null);
            assertEquals(0, collector.getAcceptedCount());
            assertTrue(collector.getEvidence().getAllTraces().isEmpty());
            assertEquals(1L, reasons(collector).get("sampledOut"));
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void wholeRequestsUseTheSameSamplingDecision() {
        CaptureConfig config = new CaptureConfig(); config.setSampleRate(.5);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        try {
            for (int request = 0; request < 40; request++) {
                RuntimeTraceContext.bind(new RuntimeTraceContext("request-" + request));
                long before = collector.getAcceptedCount();
                for (int event = 0; event < 8; event++) {
                    CaptureRecord record = collector.newRecord(ExecuteType.SELECT, "select 1");
                    collector.finish(record, System.nanoTime(), true, null);
                }
                long count = collector.getAcceptedCount() - before;
                assertTrue(count == 0 || count == 8, "a request may not be sampled one event at a time");
                collector.completeTrace(RuntimeTraceContext.get(), 200, null);
                RuntimeTraceContext.unbind();
            }
            assertTrue(collector.getAcceptedCount() > 0);
            assertTrue(collector.getDroppedCount() > 0);
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void timedCaptureExpiresAndCanResumeWithoutStoppingConsumer() throws Exception {
        CaptureConfig config = new CaptureConfig(); config.setCaptureEnabled(false);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        try {
            collector.collect(new CaptureRecord());
            assertEquals(1L, reasons(collector).get("capturePaused"));
            collector.startTemporaryCapture(30, 1, "NONE");
            CaptureRecord record = collector.newRecord(ExecuteType.SELECT, "select 1");
            assertNull(record.getRawStackTrace());
            collector.collect(record);
            Thread.sleep(45);
            assertEquals(false, collector.getCaptureStatus().get("enabled"));
            collector.collect(new CaptureRecord());
            assertEquals(2L, reasons(collector).get("capturePaused"));
            collector.resumeCapture();
            collector.collect(new CaptureRecord());
            assertEquals(2, collector.getAcceptedCount());
            assertTrue(collector.isStarted());
            assertTrue((Long) collector.getCaptureStatus().get("overheadSamples") > 0);
            assertThrows(IllegalArgumentException.class, () -> collector.startTemporaryCapture(0, 1, "FULL"));
            assertThrows(IllegalArgumentException.class, () -> collector.startTemporaryCapture(20, Double.NaN, "FULL"));
            assertThrows(IllegalArgumentException.class, () -> collector.startTemporaryCapture(20, 1, "INVALID"));
        } finally { collector.stop(); }
    }

    @Test void pauseInMiddleOfRequestMakesTheEvidencePartial() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig()); collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("interrupted"); RuntimeTraceContext.bind(context);
        try {
            CaptureRecord captured = collector.newRecord(ExecuteType.SELECT, "select 1");
            collector.finish(captured, System.nanoTime(), true, null);
            collector.pauseCapture();
            collector.finish(collector.newRecord(ExecuteType.SELECT, "select 2"), System.nanoTime(), true, null);
            collector.completeTrace(context, 200, null);
            await(collector, 1);
            assertTrue(collector.getEvidence().getTrace(context.getStoryInstanceId()).getDroppedEventCount()>0);
            assertFalse(collector.getEvidence().getTrace(context.getStoryInstanceId()).isBaselineEligible());
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void errorSlowStrategyKeepsOnlyUsefulFullStacks() throws Exception {
        CaptureConfig config = new CaptureConfig(); config.setStackStrategy("ERROR_SLOW"); config.setSlowSqlThresholdMs(10);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        try {
            CaptureRecord fast = collector.newRecord(ExecuteType.SELECT, "select 1"); fast.setCostMs(1); collector.collect(fast);
            CaptureRecord slow = collector.newRecord(ExecuteType.SELECT, "select 2"); slow.setCostMs(20); collector.collect(slow);
            CaptureRecord error = collector.newRecord(ExecuteType.SELECT, "select 3"); error.markFailed(new IllegalStateException("failure")); collector.collect(error);
            await(collector, 3);
            assertTrue(collector.getEvidence().getById(fast.getId()).getCallStack().isEmpty());
            assertFalse(collector.getEvidence().getById(slow.getId()).getCallStack().isEmpty());
            assertFalse(collector.getEvidence().getById(error.getId()).getCallStack().isEmpty());
        } finally { collector.stop(); }
    }

    @Test void temporaryCaptureRestoresOriginalPolicyAndResumeCancelsConfiguredDeadline() throws Exception {
        CaptureConfig config = new CaptureConfig(); config.setSampleRate(.25); config.setStackStrategy("NONE");
        config.setCaptureDurationMs(15);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        try {
            Thread.sleep(25);
            assertEquals(false, collector.getCaptureStatus().get("enabled"));
            collector.resumeCapture();
            assertEquals(true, collector.getCaptureStatus().get("enabled"));
            assertEquals(0L, collector.getCaptureStatus().get("untilEpochMs"));
            collector.startTemporaryCapture(25, 1, "FULL");
            assertEquals(1.0, collector.getCaptureStatus().get("sampleRate"));
            assertEquals("FULL", collector.getCaptureStatus().get("stackStrategy"));
            Thread.sleep(40);
            assertEquals(true, collector.getCaptureStatus().get("enabled"));
            assertEquals(.25, collector.getCaptureStatus().get("sampleRate"));
            assertEquals("NONE", collector.getCaptureStatus().get("stackStrategy"));
            assertNull(collector.newRecord(ExecuteType.SELECT, "select 1").getCaller());
        } finally { collector.stop(); }
        assertThrows(IllegalStateException.class, collector::resumeCapture);
    }

    @Test void changingTemporaryRateDoesNotSplitAnAlreadySelectedRequest() {
        CaptureConfig config = new CaptureConfig(); config.setSampleRate(0);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("selected-before-rate-change"); RuntimeTraceContext.bind(context);
        try {
            collector.startTemporaryCapture(60000, 1, "NONE");
            collector.collect(collector.newRecord(ExecuteType.SELECT, "select 1"));
            collector.startTemporaryCapture(60000, 0, "NONE");
            collector.collect(collector.newRecord(ExecuteType.SELECT, "select 2"));
            assertEquals(2, collector.getAcceptedCount());
            collector.completeTrace(context, 200, null);
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void transportedRecordKeepsItsOriginalCallStackWithoutLocalRawSnapshot() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig()); collector.start();
        try {
            CaptureRecord remote = new CaptureRecord(); remote.setType(ExecuteType.HTTP); remote.setSql("GET /remote");
            remote.setCallStack(java.util.Collections.singletonList(com.dlz.lens.protocol.model.StackFrame.fromStackTraceElement(
                    new StackTraceElement("remote.order.Service", "lookup", "Service.java", 42))));
            collector.collect(remote); await(collector, 1);
            assertEquals(1, collector.getEvidence().getById(remote.getId()).getCallStack().size());
            assertEquals("remote.order.Service", collector.getEvidence().getById(remote.getId()).getCallStack().get(0).getClassName());
            assertEquals(42, collector.getEvidence().getById(remote.getId()).getCallStack().get(0).getLineNumber());
        } finally { collector.stop(); }
    }

    @Test void unsampledAsyncRecordCannotAppearAfterPolicyChanges() {
        CaptureConfig config = new CaptureConfig(); config.setSampleRate(0);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("unsampled-future"); RuntimeTraceContext.bind(context);
        try {
            CaptureRecord pending = collector.newRecord(ExecuteType.REDIS, "GET");
            collector.completeTrace(context, 200, null);
            collector.startTemporaryCapture(60000, 1, "FULL");
            collector.finish(pending, System.nanoTime(), true, null);
            assertEquals(0, collector.getAcceptedCount());
            assertTrue(collector.getEvidence().getAllTraces().isEmpty());
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @Test void requestThatStartsPausedCannotBecomeACompleteBaselineWhenResumedMidway() throws Exception {
        CaptureConfig config = new CaptureConfig(); config.setCaptureEnabled(false);
        RecordingRuntime collector = new RecordingRuntime(config); collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("starts-paused"); RuntimeTraceContext.bind(context);
        try {
            collector.collect(collector.newRecord(ExecuteType.SELECT, "select 1"));
            collector.resumeCapture();
            collector.collect(collector.newRecord(ExecuteType.SELECT, "select 2"));
            collector.completeTrace(context, 200, null);
            await(collector, 1);
            assertFalse(collector.getEvidence().getTrace(context.getStoryInstanceId()).isBaselineEligible());
            assertTrue(collector.getEvidence().getTrace(context.getStoryInstanceId()).getDroppedEventCount()>0);
        } finally { RuntimeTraceContext.unbind(); collector.stop(); }
    }

    @SuppressWarnings("unchecked") private Map<String, Long> reasons(RecordingRuntime collector) {
        return (Map<String, Long>) collector.getCaptureStatus().get("droppedByReason");
    }
    private void await(RecordingRuntime collector, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (collector.getEvidence().size() < count && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(count, collector.getEvidence().size());
    }
}
