package com.dlz.lens.protocol.plugin;

import com.dlz.lens.protocol.model.ExecuteType;

/** Nonblocking capture boundary. Plugins never access transport or query storage. */
public interface CaptureService {
    default CaptureScope begin(ExecuteType type, String target) {
        try {
            return isStarted()
                    ? new CaptureScope(this, newRecord(type, target))
                    : CaptureScope.noop();
        } catch (Throwable ignored) {
            return CaptureScope.noop();
        }
    }

    CaptureRecord newRecord(ExecuteType type, String target, int skipDepth);

    default CaptureRecord newRecord(ExecuteType type, String target) {
        return newRecord(type, target, 2);
    }

    void collect(CaptureRecord record);

    default void record(CaptureRecord record) {
        collect(record);
    }

    void finish(CaptureRecord record, long startedNanos, boolean success, Throwable failure);

    boolean isStarted();

    boolean isRecordCaptureEnabled(CaptureRecord record);

    boolean captureParameters();

    void captureFailed(String adapter);

    default String resolveSource(String className, String fileName) {
        return null;
    }
}
