package com.dlz.lens.client.api;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import java.util.*;
import java.util.function.Supplier;

/** Optional manual evidence; automatic adapters do not require this API. */
public final class LensTools {
    private final Supplier<ClientCaptureRuntime> collectors;
    public LensTools(Supplier<ClientCaptureRuntime> collectors) { this.collectors = collectors; }
    public static LensTools noop() { return new LensTools(() -> null); }
    private ClientCaptureRuntime active() {
        try { ClientCaptureRuntime c = collectors.get(); return c != null && c.isStarted() ? c : null; }
        catch (Throwable ignored) { return null; }
    }
    /** Use stable step names and categorical attributes, never credentials or personal data. */
    public Step step(String name) {
        ClientCaptureRuntime c = active();
        if (c == null || RuntimeTraceContext.get() == null || !label(name)) return Step.NOOP;
        try {
            CaptureRecord record = c.newRecord(ExecuteType.METHOD, name, 2);
            record.setOperationType("BUSINESS_STEP");
            return new Step(c, record, System.nanoTime());
        } catch (Throwable failure) { c.captureFailed("manual"); return Step.NOOP; }
    }
    public Runnable wrap(Runnable task) {
        if (active() == null) return task;
        try { return RuntimeTraceContext.wrap(task); } catch (Throwable ignored) { return task; }
    }
    private static boolean label(String value) { return value != null && value.matches("[A-Za-z0-9_.:-]{1,64}"); }
    public static final class Step implements AutoCloseable {
        private static final Step NOOP = new Step(null, null, 0);
        private final ClientCaptureRuntime collector;
        private final CaptureRecord record;
        private final long started;
        private Throwable failure;
        private boolean closed;
        private Step(ClientCaptureRuntime collector, CaptureRecord record, long started) { this.collector = collector; this.record = record; this.started = started; }
        public Step attribute(String key, String value) {
            if (record == null || closed || !label(key) || !label(value)) return this;
            if (key.toLowerCase(Locale.ROOT).matches(".*(token|password|secret|credential|authorization|cookie).*")) return this;
            try {
                List<String> tags = record.getTags(); if (tags == null) { tags = new ArrayList<>(); record.setTags(tags); }
                if (tags.size() < 16) tags.add(key + "=" + value);
            } catch (Throwable ignored) { collector.captureFailed("manual"); }
            return this;
        }
        public Step failed(Throwable error) { if (record != null) failure = error; return this; }
        @Override public void close() {
            if (record == null || closed) return; closed = true;
            try { collector.finish(record, started, failure == null, failure); }
            catch (Throwable ignored) { collector.captureFailed("manual"); }
        }
    }
}
