package com.dlz.lens.protocol.plugin;

import com.dlz.lens.protocol.model.ExecuteType;

/** Safe disabled runtime. Calls allocate no events and start no resources. */
public enum NoopCaptureService implements CaptureService {
    INSTANCE;

    public CaptureRecord newRecord(ExecuteType type, String target, int skip) {
        return null;
    }

    public void collect(CaptureRecord record) {}

    public void finish(CaptureRecord record, long start, boolean success, Throwable failure) {}

    public boolean isStarted() {
        return false;
    }

    public boolean isRecordCaptureEnabled(CaptureRecord record) {
        return false;
    }

    public boolean captureParameters() {
        return false;
    }

    public void captureFailed(String adapter) {}
}
