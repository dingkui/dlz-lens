package com.dlz.lens.admin.ingestion;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.admin.analysis.*;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.model.*;
import com.dlz.lens.admin.storage.InMemoryStorage;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.*;

import java.util.*;
import java.util.function.Consumer;
import com.dlz.lens.admin.storage.RunCleanup;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

public final class AdminEventProcessor implements AutoCloseable {
    @Getter private final AdminProcessingConfig config;
    @Getter private final InMemoryStorage storage;
    @Getter private final StoryEngine storyEngine;
    private final List<SqlEventListener> listeners = new CopyOnWriteArrayList<>();
    private final List<TraceFinalizationListener> traceListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> clearListeners = new CopyOnWriteArrayList<>(),
            shutdownListeners = new CopyOnWriteArrayList<>();
    @Setter private java.util.function.Supplier<Map<String, Object>> storageDiagnostics;
    private java.util.function.Supplier<Map<String, Object>> ingestionDiagnostics;

    public void setIngestionDiagnostics(
            java.util.function.Supplier<Map<String, Object>> diagnostics) {
        ingestionDiagnostics = diagnostics;
    }

    private boolean started;
    private boolean closed;
    @Getter private volatile boolean shutdownComplete;
    private final AtomicLong accepted = new AtomicLong(),
            sanitizationFailures = new AtomicLong(),
            shutdownFailures = new AtomicLong();

    public AdminEventProcessor(AdminProcessingConfig config) {
        this.config = config;
        storage = new InMemoryStorage(config);
        storyEngine =
                new StoryEngine(
                        com.dlz.lens.admin.config.BuildIdentities.detect(
                                config.getAppName(), config.getBuildVersion()),
                        new StoryCompiler(config.getNPlusOneThreshold()),
                        new StoryCatalog(config.getMaxStoryTypes()));
    }

    public synchronized void start() {
        if (!closed) started = true;
    }

    public synchronized boolean isStarted() {
        return started && !closed;
    }

    public synchronized void collect(SqlRecord record) {
        collectBatch(Collections.singletonList(record));
    }

    public synchronized void collectBatch(List<SqlRecord> records) {
        Set<RequestTrace> changed = new LinkedHashSet<>();
        try {
            for (SqlRecord record : records) collectOne(record, changed);
        } finally {
            for (RequestTrace trace : changed) finalizeEvidence(trace, identity(trace));
        }
    }

    private void collectOne(SqlRecord record, Set<RequestTrace> changed) {
        if (!isStarted() || record == null) return;
        if (storage.getById(record.getId()) != null) return;
        try {
            record.caseSql = com.dlz.lens.admin.workspace.CaseSql.capture(record);
            new com.dlz.lens.admin.security.DefaultLensSanitizer(config).sanitize(record);
        } catch (RuntimeException failure) {
            sanitizationFailures.incrementAndGet();
            throw failure;
        }
        // The global ring can evict an event while its completed execution still retains it.
        boolean indexed = storage.alreadyInCompletedTrace(record);
        storage.record(record, !indexed);
        accepted.incrementAndGet();
        for (SqlEventListener listener : listeners) listener.onEvent(record);
        if (indexed) return;
        RequestTrace trace = storage.getTrace(record.getStoryInstanceId());
        if (trace != null && trace.isCompleted()) changed.add(trace);
    }

    public void record(SqlRecord record) {
        collect(record);
    }

    public void completeTrace(TraceCompletion completion) {
        completeTrace(completion, null);
    }

    public void completeTrace(TraceCompletion c, BuildIdentity identity) {
        completeTrace(c, identity, null);
    }

    public synchronized void completeTrace(TraceCompletion c, BuildIdentity identity, String instanceId) {
        if (c == null || !isStarted()) return;
        storage.markDroppedEvents(c.getStoryInstanceId(), c.getDroppedEventCount());
        storage.completeTrace(
                c.getStoryInstanceId(),
                c.getTraceId(),
                c.getSegmentId(),
                c.getRequestUrl(),
                c.getRequestMethod(),
                c.getRouteTemplate(),
                c.getEntryClassName(),
                c.getEntryMethodName(),
                c.getStartTime(),
                c.getEndTime(),
                c.getTotalCostMs(),
                c.getHttpStatus(),
                c.getErrorType(),
                c.getErrorMessage());
        applyBuildIdentity(
                c.getStoryInstanceId(),
                identity == null ? storyEngine.getBuildIdentity() : identity);
        RequestTrace trace = storage.getTrace(c.getStoryInstanceId());
        if (trace == null) return;
        if (instanceId != null) trace.setInstanceId(instanceId);
        trace.setTriggerType(c.getTriggerType());
        trace.setRequestExceptionDetails(c.getExceptionDetails());
        trace.setRequestExceptionTruncated(c.isExceptionTruncated());
        trace.setScenario(c.getScenario());
        trace.setInputLabel(c.getInputLabel());
        trace.setEnvironmentLabel(c.getEnvironmentLabel());
        finalizeEvidence(trace, identity);
    }

    private BuildIdentity identity(RequestTrace trace) {
        BuildIdentity b = new BuildIdentity();
        b.setAppName(trace.getAppName());
        b.setBuildId(trace.getBuildId());
        b.setVersion(trace.getBuildVersion());
        b.setEnvironment(trace.getBuildEnvironment());
        return b;
    }

    private void finalizeEvidence(RequestTrace trace, BuildIdentity identity) {
        if (identity != null && identity.getGitCommit() != null) trace.setGitCommit(identity.getGitCommit());
        if (config.isStoryEnabled()) {
            var observation = storyEngine.observe(trace, identity);
            trace.setCatalogPathId(observation.getPathHash());
            trace.setObservedFamilyId(observation.getFamilyId());
            trace.setObservedTypeId(observation.getStoryTypeId());
        }
        trace.setEvidenceFinalized(true);
        for (TraceFinalizationListener listener : traceListeners) listener.onFinalized(trace);
    }

    public synchronized void stop() {
        close();
    }

    public synchronized void close() {
        if (closed) return;
        started = false;
        closed = true;
        storyEngine.closeAfterFlush(
                () -> {
                    try {
                        for (Runnable r : shutdownListeners)
                            try {
                                r.run();
                            } catch (RuntimeException failure) {
                                shutdownFailures.incrementAndGet();
                            }
                    } finally {
                        shutdownComplete = true;
                    }
                });
    }

    public void addShutdownListener(Runnable r) {
        shutdownListeners.add(r);
    }

    @Setter private Consumer<Runnable> cleanupGate = Runnable::run;
    @Setter private Consumer<RunCleanup> cleanupJournal = plan -> {};
    private final List<Consumer<String>> entryRemovers = new CopyOnWriteArrayList<>();

    public void addEntryRemovalListener(Consumer<String> listener) { entryRemovers.add(listener); }

    public synchronized int cleanup(String app, boolean deleteEntries) {
        var plan = new RunCleanup(app,deleteEntries);
        cleanupGate.accept(() -> {
            storage.getAllTraces().forEach(plan::consider);
            cleanupJournal.accept(plan);
            storage.cleanup(plan);
            storyEngine.cleanup(plan);
            if (deleteEntries) entryRemovers.forEach(listener -> listener.accept(app));
        });
        return plan.count();
    }

    public synchronized void clear() {
        storage.clear();
        storyEngine.clear();
        for (Runnable r : clearListeners) r.run();
    }

    public void setStoryStore(StoryStore store) {
        storyEngine.setStore(store);
    }

    public void addListener(SqlEventListener l) {
        listeners.add(l);
    }

    public void removeListener(SqlEventListener l) {
        listeners.remove(l);
    }

    public void addTraceFinalizationListener(TraceFinalizationListener l) {
        traceListeners.add(l);
    }

    public void removeTraceFinalizationListener(TraceFinalizationListener l) {
        traceListeners.remove(l);
    }

    public void addClearListener(Runnable l) {
        clearListeners.add(l);
    }

    public void removeClearListener(Runnable l) {
        clearListeners.remove(l);
    }

    public Map<String, Object> getStorageDiagnostics() {
        return storageDiagnostics == null ? Collections.emptyMap() : storageDiagnostics.get();
    }

    public long getSanitizationFailureCount() {
        return sanitizationFailures.get();
    }

    public long getAcceptedCount() {
        return accepted.get();
    }

    public long getDroppedCount() {
        return 0;
    }

    public int getQueueSize() {
        return 0;
    }

    public Map<String, Object> getCaptureStatus() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("enabled", isStarted());
        s.put("role", "ADMIN_RECEIVER");
        s.put("acceptedCount", accepted.get());
        s.put("sanitizationFailures", sanitizationFailures.get());
        s.put("shutdownFailures", shutdownFailures.get());
        if (ingestionDiagnostics != null) s.put("ingestion", ingestionDiagnostics.get());
        return s;
    }

    private void applyBuildIdentity(String storyInstanceId, BuildIdentity identity) {
        RequestTrace trace = storage.getTrace(storyInstanceId);
        if (trace == null || identity == null) return;
        trace.setAppName(identity.getAppName());
        trace.setBuildId(identity.getBuildId());
        trace.setBuildVersion(identity.getVersion());
        trace.setBuildEnvironment(identity.getEnvironment());
    }
}
