package com.dlz.lens.client.capture;

import lombok.Getter;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.*;
import com.dlz.lens.client.security.*;
import com.dlz.lens.client.transport.EventTransport;
import com.dlz.lens.protocol.plugin.*;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Client-only capture pipeline. No query store, catalog, or analysis engine. */
public class ClientCaptureRuntime implements CaptureService, AutoCloseable {
    @Getter private final CaptureConfig config;
    private final CallerResolver callerResolver;
    private final SourceAnchorResolver sourceAnchorResolver;
    private final LensSanitizer sanitizer;
    private final CaptureControl captureControl;
    @Getter private final BuildIdentity buildIdentity;
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean();
    private final AtomicLong accepted = new AtomicLong(), dropped = new AtomicLong();
    private final Map<String, Boolean> sampled = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<String, Integer> droppedByRequest =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final ArrayBlockingQueue<CaptureRecord> queue;
    private final List<PendingCompletion> completions = new ArrayList<>();
    private final Object admission = new Object();
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "dlz-lens-client");
                        t.setDaemon(true);
                        return t;
                    });
    @Getter private volatile EventTransport eventTransport;
    private java.util.function.Consumer<String> failures = key -> {};

    public ClientCaptureRuntime(CaptureConfig config) {
        this.config = config;
        queue = new ArrayBlockingQueue<>(config.getQueueCapacity());
        captureControl = new CaptureControl(config);
        callerResolver = new CallerResolver(config);
        sourceAnchorResolver = new SourceAnchorResolver(config);
        sanitizer = new DefaultLensSanitizer(config);
        buildIdentity = BuildIdentities.detect(config.getAppName(), config.getBuildVersion());
        SourcePathResolver.setSourceRoots(config.getSourceRoots());
        CaptureContexts.install(new ClientContextAccess());
    }

    public void setCaptureFailureListener(java.util.function.Consumer<String> listener) {
        failures = listener == null ? key -> {} : listener;
    }

    public void captureFailed(String adapter) {
        try {
            failures.accept(adapter);
        } catch (Throwable ignored) {
        }
    }

    public synchronized void start() {
        if (closed.get() || !started.compareAndSet(false, true)) return;
        worker.scheduleWithFixedDelay(this::drainSafely, 0, 20, TimeUnit.MILLISECONDS);
    }

    public boolean isStarted() {
        return started.get() && !closed.get() && (eventTransport == null || eventTransport.canCollect());
    }

    public boolean captureParameters() {
        return config.isCaptureParameters();
    }

    public String resolveSource(String type, String file) {
        return SourcePathResolver.resolve(type, file);
    }

    public void setRemoteEventTransport(EventTransport transport) {
        if (started.get()) throw new IllegalStateException("Configure transport before start");
        eventTransport = transport;
    }

    private boolean shouldSample(CaptureRecord record) {
        return record.getCaptureSamplingDecision() != null
                ? record.getCaptureSamplingDecision()
                : record.getStoryInstanceId()==null
                        ? captureControl.sample(record.getId()) : shouldSampleStory(record.getStoryInstanceId());
    }

    private boolean shouldSampleStory(String id) {
        return sampled.computeIfAbsent(id, captureControl::sample);
    }

    private void drop(CaptureRecord record, String reason) {
        dropped.incrementAndGet();
        captureControl.dropped(reason);
        if (record.getStoryInstanceId() != null)
            droppedByRequest.merge(record.getStoryInstanceId(), 1, Integer::sum);
    }

    public void collect(CaptureRecord record) {
        if (!isStarted() || record == null || CaptureSuppression.isSuppressed()) return;
        if (!captureControl.isEnabled()) {
            drop(record, "capturePaused");
            return;
        }
        if (!shouldSample(record)) {
            dropped.incrementAndGet();
            captureControl.dropped("sampledOut");
            return;
        }
        try {
            sanitizer.sanitize(record);
        } catch (Throwable failure) {
            drop(record, "sanitization");
            captureFailed("client");
            return;
        }
        synchronized (admission) {
            if (!isStarted()) return;
            if (queue.offer(record)) accepted.incrementAndGet();
            else drop(record, "queueFull");
        }
    }

    public boolean isRecordCaptureEnabled(CaptureRecord record) {
        return isStarted() && record != null && captureControl.isEnabled() && shouldSample(record);
    }

    public void completeTrace(RuntimeTraceContext context, int status, Throwable failure) {
        if (context == null || !isStarted() || !shouldSampleStory(context.getStoryInstanceId()))
            return;
        try {
            TraceCompletion c =
                    TraceCompletions.from(
                            context,
                            status,
                            failure,
                            sanitizer.sanitizeRequestUrl(context.getRequestUrl()),
                            failure == null
                                    ? null
                                    : sanitizer.sanitizeErrorMessage(failure.getMessage()));
            if (failure != null) {
                CaptureRecord error = new CaptureRecord();
                error.markFailed(failure);
                sanitizer.sanitize(error);
                c.setExceptionDetails(error.getExceptionDetails());
                c.setExceptionTruncated(error.isExceptionTruncated());
            }
            synchronized (admission) {
                if (!isStarted()) return;
                if (completions.size() >= config.getQueueCapacity()) {
                    dropped.incrementAndGet();
                    captureFailed("client");
                    return;
                }
                completions.add(
                        new PendingCompletion(
                                context,
                                c,
                                System.currentTimeMillis()
                                        + Math.max(100, config.getStoryAsyncTimeoutMs())));
            }
        } catch (Throwable ignored) {
            captureFailed("client");
        }
    }

    private void drainSafely() {
        try {
            drain(false);
        } catch (Throwable failure) {
            captureFailed("client");
        }
    }

    private static final class WaitSummary {
        final CaptureRecord sample;
        long total, last;
        int count;
        WaitSummary(CaptureRecord record) {sample=record;}
        void add(CaptureRecord r) {
            count++;
            total+=r.getCostMs();
            last=r.getTimestamp();
            sample.setCostMs(Math.max(sample.getCostMs(),r.getCostMs()));
        }
    }
    private final Map<String, WaitSummary> waits = new HashMap<>();
    private long nextSummary = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);

    private boolean aggregate(CaptureRecord r) {
        if (!config.isPerformanceEnabled() || r.getStoryInstanceId()!=null || r.getTraceId()!=null
                || r.isError() || r.getCaller()==null || r.getTags()==null
                || !r.getTags().contains("REDIS_NULL_RESULT") || r.exceedsSlowThreshold(0)) return false;
        for (String tag:r.getTags()) if (tag.startsWith("REDIS_WAIT_MS=")) {
            long timeout=Long.parseLong(tag.substring(14));
            if (timeout<=0 || r.getCostMs()+50<timeout) return false;
            String key=r.getCaller().getClassName()+"#"+r.getCaller().getMethodName()+":"+r.getCaller().getLineNumber()
                    +r.getOperationType()+tag;
            WaitSummary first=waits.get(key);
            if (first==null) {
                if (waits.size()>=256) return false;
                first=new WaitSummary(r);
                waits.put(key,first);
            }
            first.add(r);
            return true;
        }
        return false;
    }

    private void drain(boolean force) {
        CaptureRecord record;
        while ((record = queue.poll()) != null) {
            try {
                if (aggregate(record)) continue;
                resolveCallStack(record);
                if (eventTransport != null) eventTransport.publish(record);
            } catch (Throwable failure) {
                drop(record, "transport");
                captureFailed("client");
            }
        }
        if (force || System.nanoTime() >= nextSummary) {
            nextSummary=System.nanoTime()+TimeUnit.MINUTES.toNanos(1);
            for (WaitSummary summary:waits.values()) {
                CaptureRecord wait=summary.sample;
                wait.addTag("REDIS_IDLE_COUNT="+summary.count);
                wait.addTag("REDIS_IDLE_TOTAL_MS="+summary.total);
                wait.addTag("REDIS_IDLE_LAST="+summary.last);
                resolveCallStack(wait);
                if (eventTransport!=null) eventTransport.publish(wait);
            }
            waits.clear();
        }
        List<PendingCompletion> ready = new ArrayList<>();
        synchronized (admission) {
            if (!force && !queue.isEmpty()) return;
            Iterator<PendingCompletion> it = completions.iterator();
            while (it.hasNext()) {
                PendingCompletion p = it.next();
                boolean async = p.context.getActiveAsyncCount() > 0;
                if (!force && async && System.currentTimeMillis() < p.deadline) continue;
                p.completion.setDroppedEventCount(
                        droppedByRequest.getOrDefault(p.context.getStoryInstanceId(), 0)
                                + (async ? 1 : 0));
                droppedByRequest.remove(p.context.getStoryInstanceId());
                sampled.remove(p.context.getStoryInstanceId());
                it.remove();
                ready.add(p);
            }
        }
        for (PendingCompletion p : ready)
            try {
                if (eventTransport != null) eventTransport.complete(p.completion);
            } catch (Throwable failure) {
                captureFailed("client");
            }
    }

    public void stop() {
        close();
    }

    public void close() {
        synchronized (admission) {
            if (!closed.compareAndSet(false, true)) return;
            started.set(false);
        }
        worker.shutdown();
        try {
            if (!worker.awaitTermination(30, TimeUnit.SECONDS)) worker.shutdownNow();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        drain(true);
        if (eventTransport != null) eventTransport.close();
    }

    public long getDroppedCount() {
        return dropped.get();
    }

    public long getAcceptedCount() {
        return accepted.get();
    }

    public int getQueueSize() {
        return queue.size();
    }

    public Map<String, Object> getCaptureStatus() {
        return captureControl.snapshot(accepted.get(), dropped.get());
    }

    public void startTemporaryCapture(long duration, double rate, String strategy) {
        requireRunning();
        captureControl.temporary(duration, rate, strategy);
    }

    public void pauseCapture() {
        requireRunning();
        captureControl.pause();
    }

    public void resumeCapture() {
        requireRunning();
        captureControl.resume();
    }

    private void requireRunning() {
        if (!isStarted()) throw new IllegalStateException("Client capture runtime is not running");
    }

    private static final class PendingCompletion {
        final RuntimeTraceContext context;
        final TraceCompletion completion;
        final long deadline;

        PendingCompletion(RuntimeTraceContext context, TraceCompletion completion, long deadline) {
            this.context = context;
            this.completion = completion;
            this.deadline = deadline;
        }
    }

    public CaptureRecord newRecord(ExecuteType type, String sql) {
        return newRecord(type, sql, 2);
    }

    public CaptureRecord newRecord(ExecuteType type, String sql, int callerSkipDepth) {
        long captureStarted = System.nanoTime();
        CaptureRecord record = new CaptureRecord();
        record.setType(type);
        record.setSql(sql);
        record.setOperationType(deriveOperationType(type, sql));

        // RuntimeTraceContext 是 ThreadLocal.get()，O(1)
        fillTraceInfo(record);
        String strategy = captureControl.getStackStrategy();
        record.setCaptureStackStrategy(strategy);
        boolean selected = shouldSample(record);
        record.setCaptureSamplingDecision(selected);
        if (isStarted() && captureControl.isEnabled() && selected && !"NONE".equals(strategy)) {
            StackTraceElement[] rawStack = new Throwable().getStackTrace();
            record.setStackSkipDepth(callerSkipDepth + 1);
            record.setCaller(callerResolver.resolveFromStack(rawStack, callerSkipDepth + 1));
            if (!"CALLER".equals(strategy)) {
                if (config.isStackFilterEnabled()) {
                    rawStack = compactStack(rawStack, callerSkipDepth + 1);
                    record.setStackSkipDepth(0);
                    record.addTag("STACK_FILTER_V1");
                }
                record.setRawStackTrace(rawStack);
            }
        }
        captureControl.measured(System.nanoTime() - captureStarted);
        return record;
    }

    private StackTraceElement[] compactStack(StackTraceElement[] stack, int skip) {
        List<StackTraceElement> kept = new ArrayList<>();
        Set<String> edges = new HashSet<>();
        int business = 0;
        int limit = Math.min(stack.length, skip + 128);
        for (int i = skip; i < limit; i++) {
            String name = stack[i].getClassName();
            boolean keep = i == skip;
            if (callerResolver.business(name) && business++ < 12) keep = true;
            for (String boundary : BOUNDARIES)
                if (name.startsWith(boundary) && edges.add(boundary)) keep = true;
            if (keep) kept.add(stack[i]);
        }
        if (business == 0) {
            for (int i = Math.min(limit, skip + 5) - 1; i >= skip; i--)
                if (!kept.contains(stack[i])) kept.add(1, stack[i]);
        }
        return kept.toArray(new StackTraceElement[0]);
    }

    private static final String[] BOUNDARIES = {"org.springframework.transaction.", "java.util.concurrent.",
            "org.springframework.scheduling.", "org.apache.ibatis.", "com.zaxxer.", "org.springframework.data.redis.",
            "io.lettuce.", "feign.", "org.springframework.web.client."};

    public void finish(CaptureRecord record, long startNanos, boolean success, Throwable error) {
        record.setCostMs((System.nanoTime() - startNanos) / 1_000_000);
        record.setSuccess(success);
        if (error != null) {
            record.markFailed(error);
        }
        collect(record);
    }

    private void fillTraceInfo(CaptureRecord record) {
        record.setAppName(config.getAppName());
        RuntimeTraceContext ctx = RuntimeTraceContext.get();
        if (ctx != null) {
            record.setTraceId(ctx.getTraceId());
            record.setStoryInstanceId(ctx.getStoryInstanceId());
            record.setSegmentId(ctx.getSegmentId());
            record.setLaneId(ctx.getLaneId());
            record.setParentEventId(ctx.advanceCausalChain(record.getId()));
            record.setMethodEventId(ctx.getMethodEventId());
            record.setRequestUrl(ctx.getRequestUrl());
            record.setRequestMethod(ctx.getRequestMethod());
            record.setTransactionId(ctx.getTransactionId());
            record.setConnectionId(ctx.getConnectionId());
            record.setSeqInTrace(ctx.nextSeq());
        }
    }

    private String deriveOperationType(ExecuteType type, String sql) {
        if (type == null) {
            if (sql != null) {
                String s = sql.trim().toUpperCase();
                if (s.startsWith("SELECT") || s.startsWith("WITH")) return "SELECT";
                if (s.startsWith("INSERT")) return "INSERT";
                if (s.startsWith("UPDATE")) return "UPDATE";
                if (s.startsWith("DELETE")) return "DELETE";
                if (s.startsWith("BEGIN")) return "BEGIN";
                if (s.startsWith("COMMIT")) return "COMMIT";
                if (s.startsWith("ROLLBACK")) return "ROLLBACK";
            }
            return null;
        }
        switch (type) {
            case SELECT:
                return "SELECT";
            case INSERT:
                return "INSERT";
            case UPDATE:
                return "UPDATE";
            case DELETE:
                return "DELETE";
            case TX:
                if (sql != null) {
                    String s = sql.trim().toUpperCase();
                    if (s.startsWith("BEGIN")) return "BEGIN";
                    if (s.startsWith("COMMIT")) return "COMMIT";
                    if (s.startsWith("ROLLBACK_SAVEPOINT") || s.startsWith("ROLLBACK TO"))
                        return "ROLLBACK_SAVEPOINT";
                    if (s.startsWith("ROLLBACK")) return "ROLLBACK";
                }
                return "TX";
            case SQL:
            case OTHER_SQL:
                if (sql != null) {
                    String s = sql.trim().toUpperCase();
                    if (s.startsWith("SELECT")) return "SELECT";
                    if (s.startsWith("INSERT")) return "INSERT";
                    if (s.startsWith("UPDATE")) return "UPDATE";
                    if (s.startsWith("DELETE")) return "DELETE";
                }
                return "OTHER";
            case REDIS:
                return "REDIS";
            case HTTP:
                return "HTTP";
            case MQ:
                return "MQ";
            default:
                return type.name();
        }
    }

    private void resolveCallStack(CaptureRecord record) {
        StackTraceElement[] rawStack = record.getRawStackTrace();
        int skipCount = record.getStackSkipDepth();
        try {
            List<StackFrame> frames = new ArrayList<>();
            int maxFrames = config.getMaxStackFrames();
            String strategy = record.getCaptureStackStrategy();
            boolean includeStack =
                    rawStack != null
                            && (!"ERROR_SLOW".equals(strategy)
                                    || record.isError()
                                    || record.exceedsSlowThreshold(config.getSlowSqlThresholdMs()));
            for (int i = skipCount;
                    includeStack && i < Math.min(rawStack.length, skipCount + maxFrames);
                    i++) {
                StackFrame frame = StackFrame.fromStackTraceElement(rawStack[i]);
                // 消费线程做源码路径解析（重活，不阻塞业务线程）
                frame.setFilePath(
                        SourcePathResolver.resolve(frame.getClassName(), frame.getFileName()));
                frames.add(frame);
            }
            if (rawStack != null || record.getCallStack() == null) record.setCallStack(frames);

            // 补全 caller 的源码绝对路径（护城河：IDE 一键跳转）
            CallerInfo caller = record.getCaller();
            if (caller != null && caller.getFilePath() == null) {
                caller.setFilePath(
                        SourcePathResolver.resolve(caller.getClassName(), caller.getFileName()));
            }
            if (rawStack != null || record.getSourceAnchors() == null)
                record.setSourceAnchors(sourceAnchorResolver.resolve(record));
            resolveExceptionStacks(record.getExceptionDetails());
            record.setRawStackTrace(null);
        } catch (Throwable ignored) {
        }
    }

    private void resolveExceptionStacks(List<ExceptionDetail> details) {
        if (details == null) return;
        for (ExceptionDetail detail : details) {
            if (detail == null || detail.getStack() == null) continue;
            for (StackFrame frame : detail.getStack()) {
                if (frame == null) continue;
                String resolved =
                        SourcePathResolver.resolve(frame.getClassName(), frame.getFileName());
                if (resolved != null) frame.setFilePath(resolved);
            }
        }
    }
}
