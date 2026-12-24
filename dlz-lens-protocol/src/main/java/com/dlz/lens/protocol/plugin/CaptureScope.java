package com.dlz.lens.protocol.plugin;

import lombok.Getter;

import java.util.concurrent.atomic.AtomicBoolean;

/** Ends an operation once; instrumentation failure cannot replace a business outcome. */
public final class CaptureScope implements AutoCloseable {
    private static final CaptureScope NOOP = new CaptureScope(null, null);

    public static CaptureScope noop() {
        return NOOP;
    }

    private final CaptureService service;
    @Getter private final CaptureRecord record;
    private final long started = System.nanoTime();
    private final AtomicBoolean ended = new AtomicBoolean();
    private Throwable failure;

    public CaptureScope(CaptureService service, CaptureRecord record) {
        this.service = service;
        this.record = record;
    }

    public CaptureScope failed(Throwable failure) {
        if (service != null && !ended.get()) this.failure = failure;
        return this;
    }

    public void close() {
        if (!ended.compareAndSet(false, true) || service == null || record == null) return;
        try {
            service.finish(record, started, failure == null, failure);
        } catch (Throwable ignored) {
            try {
                service.captureFailed("plugin");
            } catch (Throwable suppressed) {
            }
        }
    }
}
