package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.model.BuildIdentity;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Story 引擎：协调“编译 → 目录归并 → 可选持久化”的主流程。
 *
 * <p>职责：接收完整请求实例并驱动 StoryCompiler；把编译结果写入 StoryCatalog；可选挂载 StoryStore 做快照恢复、定期维护与清理；对外暴露目录统计与诊断信息，并实现 AutoCloseable 在关闭时刷盘。</p>
 */
public class StoryEngine implements AutoCloseable {
    @Getter private final StoryCompiler compiler;
    @Getter private final StoryCatalog catalog;
    @Getter private final BuildIdentity buildIdentity;
    // Guarded by catalog. Replay restores indexes without repeating catalog observations.
    private boolean applyingBatch;
    private boolean replayingAcceptedBatch;
    private volatile StoryStore store;
    @Getter private volatile String lastStoreError;
    private final AtomicBoolean storeDirty = new AtomicBoolean(false);
    private final Object storeWriteLock = new Object();
    private final AtomicBoolean storeWriteScheduled = new AtomicBoolean(false);
    private final AtomicBoolean closing = new AtomicBoolean(false);
    private final CountDownLatch storeClosed = new CountDownLatch(1);
    private final List<Runnable> closeCallbacks = new ArrayList<>();
    private final ExecutorService storeWriter =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread thread = new Thread(r, "dlz-lens-story-store");
                        thread.setDaemon(true);
                        return thread;
                    });

    public StoryEngine(BuildIdentity buildIdentity) {
        this(buildIdentity, new StoryCompiler(), new StoryCatalog());
    }

    public StoryEngine(BuildIdentity buildIdentity, StoryCompiler compiler, StoryCatalog catalog) {
        this.buildIdentity = buildIdentity;
        this.compiler = compiler;
        this.catalog = catalog;
    }

    public synchronized void setStore(StoryStore store) {
        this.store = store;
        if (store == null) return;
        try {
            catalog.restore(store.load());
            lastStoreError = null;
        } catch (Exception e) {
            lastStoreError = e.getClass().getSimpleName();
        }
    }

    public StoryObservation observe(RequestTrace trace) {
        return observe(trace, buildIdentity);
    }

    public StoryObservation observe(RequestTrace trace, BuildIdentity observationBuildIdentity) {
        StoryObservation observation;
        boolean changed, defer;
        synchronized (catalog) {
            BuildIdentity effectiveBuild =
                    observationBuildIdentity == null ? buildIdentity : observationBuildIdentity;
            observation = compiler.compile(trace, effectiveBuild);
            changed =
                    !replayingAcceptedBatch
                            && catalog.observe(observation, compiler.normalizerVersion());
            defer = applyingBatch;
            if (trace.isCompleted()) trace.setEvidenceFinalized(true);
        }
        if (changed && !defer) persist();
        return observation;
    }

    /** Catalog aggregates and their replay checkpoint enter the same snapshot. */
    public void applyAcceptedBatch(String id, Runnable restoreFacts) {
        boolean previousApplying;
        synchronized (catalog) {
            previousApplying = applyingBatch;
            boolean previousReplay = replayingAcceptedBatch;
            applyingBatch = true;
            replayingAcceptedBatch = catalog.hasAcceptedBatch(id);
            try {
                restoreFacts.run();
                catalog.acceptBatch(id);
            } finally {
                applyingBatch = previousApplying;
                replayingAcceptedBatch = previousReplay;
            }
        }
        if (!previousApplying) persist();
    }

    public void refresh(List<RequestTrace> traces) {
        if (traces == null) return;
        for (RequestTrace trace : traces)
            if (trace != null && trace.isCompleted() && trace.isEvidenceFinalized()) observe(trace);
    }

    private void saveSnapshot(StoryStore target) throws Exception {
        // Aggregate objects are mutable: keep the checkpoint and counts stable through
        // serialization.
        synchronized (catalog) {
            target.save(catalog.snapshot());
        }
    }

    private synchronized void persist() {
        if (store == null || closing.get()) return;
        storeDirty.set(true);
        if (!storeWriteScheduled.compareAndSet(false, true)) return;
        storeWriter.submit(
                () -> {
                    try {
                        while (storeDirty.getAndSet(false)) {
                            StoryStore current = store;
                            if (current == null) break;
                            try {
                                synchronized (storeWriteLock) {
                                    saveSnapshot(current);
                                }
                                lastStoreError = null;
                            } catch (Exception e) {
                                lastStoreError = e.getClass().getSimpleName();
                            }
                        }
                    } finally {
                        storeWriteScheduled.set(false);
                        if (storeDirty.get()) persist();
                    }
                });
    }

    public synchronized void clear() { updateCatalog(catalog::clear); }

    public synchronized void cleanup(com.dlz.lens.admin.storage.RunCleanup plan) {
        updateCatalog(() -> catalog.cleanup(plan));
    }

    private void updateCatalog(Runnable change) {
        synchronized (storeWriteLock) {
            change.run();
            storeDirty.set(false);
            if (store != null) {
                try {
                    saveSnapshot(store);
                    lastStoreError = null;
                } catch (Exception e) {
                    lastStoreError = e.getClass().getSimpleName();
                    throw new IllegalStateException("Cannot clear persisted Story catalog", e);
                }
            }
        }
    }

    public Map<String, Object> getStoreDiagnostics() {
        StoryStore current = store;
        if (current == null) return Collections.emptyMap();
        try {
            return current.diagnostics();
        } catch (RuntimeException e) {
            return Collections.singletonMap("error", e.getClass().getSimpleName());
        }
    }

    @Override
    public void close() throws Exception {
        closeAfterFlush(() -> {});
        storeClosed.await(3, TimeUnit.SECONDS);
    }

    /**
     * The final save and store close run behind existing writes, including when the caller's wait
     * times out.
     */
    public synchronized void closeAfterFlush(Runnable completion) {
        if (!closing.compareAndSet(false, true)) {
            if (storeClosed.getCount() == 0) completion.run();
            else closeCallbacks.add(completion);
            return;
        }
        closeCallbacks.add(completion);
        storeWriter.submit(
                () -> {
                    try {
                        synchronized (storeWriteLock) {
                            if (store != null) {
                                try {
                                    saveSnapshot(store);
                                    lastStoreError = null;
                                } catch (Exception e) {
                                    lastStoreError = e.getClass().getSimpleName();
                                }
                                try {
                                    store.close();
                                } catch (Exception e) {
                                    lastStoreError = e.getClass().getSimpleName();
                                }
                            }
                        }
                    } finally {
                        synchronized (StoryEngine.this) {
                            try {
                                for (Runnable callback : closeCallbacks) {
                                    try {
                                        callback.run();
                                    } catch (RuntimeException e) {
                                        lastStoreError = e.getClass().getSimpleName();
                                    }
                                }
                                closeCallbacks.clear();
                            } finally {
                                storeClosed.countDown();
                            }
                        }
                    }
                });
        storeWriter.shutdown();
    }
}
