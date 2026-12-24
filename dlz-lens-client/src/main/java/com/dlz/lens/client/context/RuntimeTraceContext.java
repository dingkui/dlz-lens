package com.dlz.lens.client.context;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.TriggerType;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime trace context. A distributed trace may contain many local story instances; each inbound
 * request owns exactly one storyInstanceId.
 */
public class RuntimeTraceContext implements com.dlz.lens.protocol.plugin.TraceContext {

    private static final ThreadLocal<RuntimeTraceContext> HOLDER = new ThreadLocal<>();

    /** Distributed correlation id propagated over HTTP. Kept as traceId for v1 compatibility. */
    @Getter @Setter private String traceId;
    /** Unique local inbound story identity; never taken from an untrusted inbound header. */
    @Getter @Setter private String storyInstanceId;

    @Getter @Setter private String segmentId;
    @Getter @Setter private String laneId;
    private String inheritedParentEventId;
    private String lastEventId;
    @Getter @Setter private String requestUrl;
    @Getter @Setter private String requestMethod;
    @Getter @Setter private TriggerType triggerType;
    // Synchronous scope only. An async lane may outlive its caller.
    @Getter @Setter private String methodEventId;

    @Getter @Setter private String businessFailure;

    @Getter @Setter private String routeTemplate;
    @Getter @Setter private String entryClassName;
    @Getter @Setter private String entryMethodName;
    @Getter @Setter private String transactionId;
    @Getter private final AtomicInteger seq;
    private final AtomicInteger laneSeq;
    private final AtomicInteger activeAsync;
    @Getter @Setter private long startTime;
    @Getter @Setter private long startNanos;
    @Getter @Setter private String connectionId;

    public RuntimeTraceContext() {
        this(generateId(), generateId());
    }

    /** Creates a fresh local story under an existing distributed trace id. */
    public RuntimeTraceContext(String distributedTraceId) {
        this(distributedTraceId, generateId());
    }

    public RuntimeTraceContext(String distributedTraceId, String storyInstanceId) {
        this(
                distributedTraceId,
                storyInstanceId,
                generateId(),
                "main",
                null,
                new AtomicInteger(0),
                new AtomicInteger(0),
                new AtomicInteger(0),
                System.currentTimeMillis(),
                System.nanoTime());
    }

    private RuntimeTraceContext(
            String distributedTraceId,
            String storyInstanceId,
            String segmentId,
            String laneId,
            String inheritedParentEventId,
            AtomicInteger seq,
            AtomicInteger laneSeq,
            AtomicInteger activeAsync,
            long startTime,
            long startNanos) {
        this.traceId = nonBlank(distributedTraceId, generateId());
        this.storyInstanceId = nonBlank(storyInstanceId, generateId());
        this.segmentId = nonBlank(segmentId, generateId());
        this.laneId = nonBlank(laneId, "main");
        this.inheritedParentEventId = inheritedParentEventId;
        this.seq = seq;
        this.laneSeq = laneSeq;
        this.activeAsync = activeAsync;
        this.startTime = startTime;
        this.startNanos = startNanos;
    }

    private static String generateId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }

    public int nextSeq() {
        return seq.incrementAndGet();
    }

    /** Returns the causal parent for a new event and advances this lane. */
    public synchronized String advanceCausalChain(String eventId) {
        String parent = lastEventId == null ? inheritedParentEventId : lastEventId;
        lastEventId = eventId;
        return parent;
    }

    public long totalCostMs() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    public RuntimeTraceContext startTransaction(String txId) {
        this.transactionId = txId;
        return this;
    }

    public void endTransaction() {
        this.transactionId = null;
    }

    public static void bind(RuntimeTraceContext ctx) {
        HOLDER.set(ctx);
    }

    public static void unbind() {
        HOLDER.remove();
    }

    public static RuntimeTraceContext get() {
        return HOLDER.get();
    }

    public static RuntimeTraceContext getOrCreate() {
        RuntimeTraceContext ctx = HOLDER.get();
        if (ctx == null) {
            ctx = new RuntimeTraceContext();
            HOLDER.set(ctx);
        }
        return ctx;
    }

    public static String currentTraceId() {
        RuntimeTraceContext ctx = HOLDER.get();
        return ctx == null ? null : ctx.traceId;
    }

    public static String currentStoryInstanceId() {
        RuntimeTraceContext ctx = HOLDER.get();
        return ctx == null ? null : ctx.storyInstanceId;
    }

    /** Captures a child-lane snapshot at submission time, making async scheduling deterministic. */
    public static TraceSnapshot capture() {
        RuntimeTraceContext ctx = HOLDER.get();
        return ctx == null ? null : new TraceSnapshot(ctx);
    }

    public static void replay(TraceSnapshot snapshot) {
        if (snapshot == null) return;
        RuntimeTraceContext ctx =
                new RuntimeTraceContext(
                        snapshot.traceId,
                        snapshot.storyInstanceId,
                        snapshot.segmentId,
                        snapshot.childLaneId,
                        snapshot.parentEventId,
                        snapshot.seq,
                        snapshot.laneSeq,
                        snapshot.activeAsync,
                        snapshot.startTime,
                        snapshot.startNanos);
        ctx.requestUrl = snapshot.requestUrl;
        ctx.requestMethod = snapshot.requestMethod;
        ctx.triggerType = snapshot.triggerType;
        ctx.routeTemplate = snapshot.routeTemplate;
        ctx.entryClassName = snapshot.entryClassName;
        ctx.entryMethodName = snapshot.entryMethodName;
        HOLDER.set(ctx);
    }

    public static Runnable wrap(Runnable task) {
        TraceSnapshot snapshot = capture();
        if (snapshot == null) return task;
        return () -> {
            RuntimeTraceContext previous = HOLDER.get();
            replay(snapshot);
            try {
                task.run();
            } finally {
                restore(previous);
                snapshot.complete();
            }
        };
    }

    public static <T> Callable<T> wrap(Callable<T> task) {
        TraceSnapshot snapshot = capture();
        if (snapshot == null) return task;
        return () -> {
            RuntimeTraceContext previous = HOLDER.get();
            replay(snapshot);
            try {
                return task.call();
            } finally {
                restore(previous);
                snapshot.complete();
            }
        };
    }

    private static void restore(RuntimeTraceContext previous) {
        if (previous == null) HOLDER.remove();
        else HOLDER.set(previous);
    }

    /** Immutable async propagation snapshot. */
    public static class TraceSnapshot implements com.dlz.lens.protocol.plugin.ContextSnapshot {
        @Getter private final String traceId;
        @Getter private final String storyInstanceId;
        @Getter private final String segmentId;
        private final String childLaneId;
        private final String parentEventId;
        @Getter private final String requestUrl;
        @Getter private final String requestMethod;
        private final TriggerType triggerType;
        private final String routeTemplate;
        private final String entryClassName;
        private final String entryMethodName;
        private final AtomicInteger seq;
        private final AtomicInteger laneSeq;
        private final AtomicInteger activeAsync;
        private final AtomicBoolean completionReleased = new AtomicBoolean(false);
        @Getter private final long startTime;
        @Getter private final long startNanos;

        TraceSnapshot(RuntimeTraceContext ctx) {
            this.traceId = ctx.traceId;
            this.storyInstanceId = ctx.storyInstanceId;
            this.segmentId = ctx.segmentId;
            this.childLaneId = "async-" + ctx.laneSeq.incrementAndGet();
            this.parentEventId =
                    ctx.lastEventId == null ? ctx.inheritedParentEventId : ctx.lastEventId;
            this.requestUrl = ctx.requestUrl;
            this.requestMethod = ctx.requestMethod;
            this.triggerType = ctx.triggerType;
            this.routeTemplate = ctx.routeTemplate;
            this.entryClassName = ctx.entryClassName;
            this.entryMethodName = ctx.entryMethodName;
            this.seq = ctx.seq;
            this.laneSeq = ctx.laneSeq;
            this.activeAsync = ctx.activeAsync;
            this.activeAsync.incrementAndGet();
            this.startTime = ctx.startTime;
            this.startNanos = ctx.startNanos;
        }

        public String getLaneId() {
            return childLaneId;
        }

        public int getSeq() {
            return seq.get();
        }

        public void complete() {
            if (completionReleased.compareAndSet(false, true)) activeAsync.decrementAndGet();
        }
    }

    public int getActiveAsyncCount() {
        return activeAsync.get();
    }

}
