package com.dlz.lens.protocol.plugin;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.protocol.model.ExecuteType;

import org.junit.jupiter.api.Test;

class CaptureContractTest {
    @Test
    void scopeTerminatesOnceAndPassesOriginalFailure() {
        Probe probe = new Probe();
        Throwable original = new IllegalStateException("business");
        CaptureScope scope = probe.begin(ExecuteType.HTTP, "GET");
        scope.failed(original);
        scope.close();
        scope.close();
        assertEquals(1, probe.completions);
        assertSame(original, probe.failure);
        assertFalse(probe.success);
    }

    @Test
    void instrumentationFailureCannotEscapeCloseOrRetryCompletion() {
        Probe probe = new Probe();
        probe.throwOnFinish = true;
        CaptureScope scope = probe.begin(ExecuteType.SQL, "SELECT");
        assertDoesNotThrow(scope::close);
        assertDoesNotThrow(scope::close);
        assertEquals(1, probe.completions);
        assertEquals(1, probe.degraded);
    }

    @Test
    void disabledRuntimeProducesNoEvent() {
        CaptureService noop = NoopCaptureService.INSTANCE;
        assertSame(CaptureScope.noop(), noop.begin(ExecuteType.SQL, "SELECT"));
        assertNull(noop.newRecord(ExecuteType.SQL, "SELECT"));
        assertDoesNotThrow(
                () -> {
                    noop.collect(null);
                    noop.begin(ExecuteType.SQL, "SELECT").close();
                });
    }

    static class Probe implements CaptureService {
        int completions, degraded;
        boolean success, throwOnFinish;
        Throwable failure;

        public CaptureRecord newRecord(ExecuteType type, String target, int skip) {
            return new CaptureRecord();
        }

        public void collect(CaptureRecord record) {}

        public void finish(CaptureRecord record, long start, boolean ok, Throwable original) {
            completions++;
            success = ok;
            failure = original;
            if (throwOnFinish) throw new IllegalStateException("capture");
        }

        public boolean isStarted() {
            return true;
        }

        public boolean isRecordCaptureEnabled(CaptureRecord record) {
            return true;
        }

        public boolean captureParameters() {
            return false;
        }

        public void captureFailed(String id) {
            degraded++;
        }
    }
}
