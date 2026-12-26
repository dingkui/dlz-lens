package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.BuildIdentities;
import com.dlz.lens.client.context.ClientContextAccess;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.client.context.TraceCompletions;
import com.dlz.lens.client.security.DefaultLensSanitizer;
import com.dlz.lens.client.security.LensSanitizer;
import com.dlz.lens.client.transport.EventTransport;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.transport.TraceCompletion;
import lombok.Getter;

import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client 端采集运行时：实现协议层的 {@link CaptureService}，是插件与运行时之间的粘合层。
 *
 * <p>职责范围（仅采集侧，不含查询存储、目录或分析引擎）：</p>
 * <ol>
 *   <li>创建 {@link CaptureRecord}：填充链路信息、采样决策、调用方与可选调用栈；</li>
 *   <li>接受插件完成的事件：采样过滤 → 入队前脱敏 → 有界队列 → 后台线程解析源码路径并发布给传输层；</li>
 *   <li>收集请求完成事实 {@link TraceCompletion}：等待异步分支结束或超时后提交，并附带丢弃计数；</li>
 *   <li>运行时策略控制：采样率（同一请求故事内稳定）、暂停/恢复、临时采集窗口；</li>
 *   <li>性能聚合：性能模式下把同一调用点的空结果阻塞 Redis 等待聚合成一条带计数标签的事件。</li>
 * </ol>
 *
 * <p>线程模型：业务线程只做轻量创建、采样、脱敏和入队；只有一个后台守护线程
 * {@code dlz-lens-client} 负责调用栈解析、源码路径解析、上下文补全和发布，网络与落盘由
 * {@link EventTransport} 自身线程完成。</p>
 *
 * <p>生命周期：构造后调用 {@link #start()} 启动；{@link #close()} 幂等，停止后台线程、
 * 清空队列并按需强制结束等待中的完成事实与传输层。</p>
 */
public class ClientCaptureRuntime implements CaptureService, AutoCloseable {
    /** 采集配置 */
    @Getter private final CaptureConfig config;
    /** 调用方解析器 */
    private final CallerResolver callerResolver;
    /** 来源锚点解析器（Caller V2） */
    private final SourceAnchorResolver sourceAnchorResolver;
    /** 出进程前脱敏器 */
    private final LensSanitizer sanitizer;
    /** 运行时采集策略（采样、暂停、临时窗口、统计） */
    private final CaptureControl captureControl;
    /** 构建身份（应用、版本、Git 提交、环境） */
    @Getter private final BuildIdentity buildIdentity;
    /** 启动/关闭状态标记（各只生效一次） */
    private final AtomicBoolean started = new AtomicBoolean(), closed = new AtomicBoolean();
    /** 已接受/已丢弃事件计数 */
    private final AtomicLong accepted = new AtomicLong(), dropped = new AtomicLong();
    /** 按故事实例缓存采样决策（WeakHashMap 避免长期占用内存） */
    private final Map<String, Boolean> sampled = Collections.synchronizedMap(new WeakHashMap<>());
    /** 按故事实例统计丢弃数，用于完成事实的 droppedEventCount */
    private final Map<String, Integer> droppedByRequest =
            Collections.synchronizedMap(new WeakHashMap<>());
    /** 有界事件队列（容量来自配置） */
    private final ArrayBlockingQueue<CaptureRecord> queue;
    /** 等待异步分支结束的请求完成事实列表 */
    private final List<PendingCompletion> completions = new ArrayList<>();
    /** 控制入队/完成事实提交与关闭的互斥锁 */
    private final Object admission = new Object();
    /** 单线程后台执行器：定时 drain 队列 */
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "dlz-lens-client");
                        t.setDaemon(true);
                        return t;
                    });
    /** 下游事件传输实现（null 表示只计数不入队外发） */
    @Getter private volatile EventTransport eventTransport;
    /** 采集失败监听回调 */
    private java.util.function.Consumer<String> failures = key -> {};

    /**
     * 构造运行时：初始化队列、策略、解析器、脱敏器、构建身份、源码根并注册全局 {@link CaptureContexts}。
     * 构造时不启动后台线程，需显式调用 {@link #start()}。
     */
    public ClientCaptureRuntime(CaptureConfig config) {
        this.config = config;
        this.remotePolicy = new RemotePolicy(config);
        queue = new ArrayBlockingQueue<>(config.getQueueCapacity());
        captureControl = new CaptureControl(config);
        callerResolver = new CallerResolver(config);
        sourceAnchorResolver = new SourceAnchorResolver(config);
        sanitizer = new DefaultLensSanitizer(config);
        buildIdentity = BuildIdentities.detect(config.getAppName(), config.getBuildVersion());
        SourcePathResolver.setSourceRoots(config.getSourceRoots());
        CaptureContexts.install(new ClientContextAccess());
    }

    /** 设置采集失败监听器（null 等价于清空） */
    public void setCaptureFailureListener(java.util.function.Consumer<String> listener) {
        failures = listener == null ? key -> {} : listener;
    }

    /** 上报某个适配器的采集失败；监听器异常被吞掉，不影响业务 */
    public void captureFailed(String adapter) {
        try {
            failures.accept(adapter);
        } catch (Throwable ignored) {
        }
    }

    /** 启动运行时：幂等；以 20ms 固定延迟调度后台 drain 任务 */
    public synchronized void start() {
        if (closed.get() || !started.compareAndSet(false, true)) return;
        worker.scheduleWithFixedDelay(this::drainSafely, 0, 20, TimeUnit.MILLISECONDS);
    }

    /** 是否处于运行状态：已启动、未关闭且传输层可接收 */
    public boolean isStarted() {
        return started.get() && !closed.get() && (eventTransport == null || eventTransport.canCollect());
    }

    @Getter private final RemotePolicy remotePolicy;

    /** 客户端本地限制优先于远程参数开关。 */
    public boolean captureParameters() {
        return remotePolicy.parameters();
    }

    /** 解析源码文件路径（委托 {@link SourcePathResolver}） */
    public String resolveSource(String type, String file) {
        return SourcePathResolver.resolve(type, file);
    }

    /** 设置事件传输实现；必须在 {@link #start()} 之前调用，否则抛异常 */
    public void setRemoteEventTransport(EventTransport transport) {
        if (started.get()) throw new IllegalStateException("Configure transport before start");
        eventTransport = transport;
        if (transport instanceof com.dlz.lens.client.transport.RemoteHttpEventTransport)
            ((com.dlz.lens.client.transport.RemoteHttpEventTransport)transport).attachPolicy(remotePolicy);
    }

    /**
     * 采样决策：已有决策直接返回；否则有故事实例时按故事稳定采样，无故事时按事件 ID 采样。
     */
    private boolean shouldSample(CaptureRecord record) {
        if (remotePolicy.controlled()) return true;
        return record.getCaptureSamplingDecision() != null
                ? record.getCaptureSamplingDecision()
                : record.getStoryInstanceId()==null
                        ? captureControl.sample(record.getId()) : shouldSampleStory(record.getStoryInstanceId());
    }

    /** 同一故事内所有事件共享同一采样结果（WeakHashMap 缓存）；采样率 1/0 时快速返回 */
    private boolean shouldSampleStory(String id) {
        return remotePolicy.controlled() || sampled.computeIfAbsent(id, captureControl::sample);
    }

    /** 记录一次丢弃：总丢弃数、按原因统计、按故事实例累计 */
    private void drop(CaptureRecord record, String reason) {
        dropped.incrementAndGet();
        captureControl.dropped(reason);
        if (record.getStoryInstanceId() != null)
            droppedByRequest.merge(record.getStoryInstanceId(), 1, Integer::sum);
    }

    /**
     * 提交一条已完成的采集记录：
     * 未启动/被抑制直接忽略；暂停时按 capturePaused 丢弃；采样未命中按 sampledOut 丢弃；
     * 脱敏失败按 sanitization 丢弃并上报；队列满按 queueFull 丢弃。
     * 注意脱敏发生在进入异步队列之前，保证敏感数据不跨线程边界滞留。
     */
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
            remotePolicy.protect(record);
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

    /** 判断某记录当前是否允许采集（供插件提前跳过昂贵的元数据收集） */
    public boolean isRecordCaptureEnabled(CaptureRecord record) {
        return isStarted() && record != null && captureControl.isEnabled() && shouldSample(record);
    }

    /**
     * 提交一次入站请求的完成事实：
     * 未采样/未启动直接忽略；用 {@link TraceCompletions} 生成完成记录（含失败异常图），
     * 进入等待列表，deadline = 现在 + max(100, storyAsyncTimeoutMs)。后台线程会根据异步计数决定何时最终发出。
     */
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

    /** 后台 drain 包装：任何异常只上报 client 失败，不杀死调度线程 */
    private void drainSafely() {
        try {
            drain(false);
        } catch (Throwable failure) {
            captureFailed("client");
        }
    }

    /** 空结果阻塞 Redis 等待事件的聚合样本（性能模式下使用） */
    private static final class WaitSummary {
        /** 代表样本记录（复用该记录输出聚合结果） */
        final CaptureRecord sample;
        /** 累计等待耗时与最近时间戳 */
        long total, last;
        /** 聚合次数 */
        int count;
        WaitSummary(CaptureRecord record) {sample=record;}
        void add(CaptureRecord r) {
            count++;
            total+=r.getCostMs();
            last=r.getTimestamp();
            sample.setCostMs(Math.max(sample.getCostMs(),r.getCostMs()));
        }
    }
    /** 等待聚合表（最大 256 个调用点） */
    private final Map<String, WaitSummary> waits = new HashMap<>();
    /** 下次聚合输出时间（纳秒） */
    private long nextSummary = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);

    /**
     * 尝试将记录聚合进等待样本：
     * 仅在性能模式开启、非故事内（无 storyId/traceId）、成功、有调用方、带 REDIS_NULL_RESULT 标签、
     * 且耗时与等待超时相近（costMs + 50 >= timeout）时视为“正常阻塞等待超时”，
     * 按 调用点+命令+超时标签 聚合，避免大量空闲阻塞命令刷屏。返回 true 表示已聚合。
     */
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

    /**
     * 后台排空队列：
     * <ol>
     *   <li>逐条取出记录：聚合判断 → 解析调用栈/源码路径 → 发布到传输层；发布异常按 transport 丢弃；</li>
     *   <li>每分钟或 force 时输出等待聚合样本（附加 REDIS_IDLE_COUNT/TOTAL_MS/LAST 标签）；</li>
     *   <li>处理完成事实：有活跃异步分支且未超 deadline 则继续等待；否则计算 droppedEventCount
     *       （该故事丢弃数 + 异步未完成标记 1）并发布完成事实。</li>
     * </ol>
     *
     * @param force true 表示关闭阶段的强制排空，忽略 deadline 与队列非空判断
     */
    private void drain(boolean force) {
        CaptureRecord record;
        while ((record = queue.poll()) != null) {
            try {
                if (aggregate(record)) continue;
                resolveCallStack(record);
                if (eventTransport != null) remotePolicy.event(record,eventTransport::publish);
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
                if (eventTransport != null && remotePolicy.complete(p.completion,eventTransport::publish)) eventTransport.complete(p.completion);
            } catch (Throwable failure) {
                captureFailed("client");
            }
        remotePolicy.expire(force);
    }

    /** 停止运行时的别名，等价于 {@link #close()} */
    public void stop() {
        close();
    }

    /**
     * 关闭运行时：幂等。先标记关闭并停止后台线程（最多等 30 秒，超时则中断），
     * 再强制排空队列与完成事实，最后关闭传输层。
     */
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

    /** 累计丢弃事件数 */
    public long getDroppedCount() {
        return dropped.get();
    }

    /** 累计接受事件数 */
    public long getAcceptedCount() {
        return accepted.get();
    }

    /** 当前队列中待处理事件数 */
    public int getQueueSize() {
        return queue.size();
    }

    /** 采集策略状态快照（启用状态、采样率、栈策略、剩余时长、计数、各原因丢弃数、开销统计） */
    public Map<String, Object> getCaptureStatus() {
        return captureControl.snapshot(accepted.get(), dropped.get());
    }

    /** 开启临时采集窗口（duration 毫秒、采样率 rate、栈策略），到时自动恢复先前策略 */
    public void startTemporaryCapture(long duration, double rate, String strategy) {
        requireRunning();
        captureControl.temporary(duration, rate, strategy);
    }

    /** 暂停采集（期间记录的记录按 capturePaused 丢弃） */
    public void pauseCapture() {
        requireRunning();
        captureControl.pause();
    }

    /** 恢复采集（回到配置的默认采样率与栈策略） */
    public void resumeCapture() {
        requireRunning();
        captureControl.resume();
    }

    /** 要求运行时处于活动状态，否则抛 IllegalStateException */
    private void requireRunning() {
        if (!isStarted()) throw new IllegalStateException("Client capture runtime is not running");
    }

    /** 等待异步分支完成的挂起完成事实 */
    private static final class PendingCompletion {
        /** 请求上下文（用于查询活跃异步计数） */
        final RuntimeTraceContext context;
        /** 待发出的完成事实 */
        final TraceCompletion completion;
        /** 等待截止时间（毫秒时间戳） */
        final long deadline;

        PendingCompletion(RuntimeTraceContext context, TraceCompletion completion, long deadline) {
            this.context = context;
            this.completion = completion;
            this.deadline = deadline;
        }
    }

    /** 以默认跳过深度 2 创建记录 */
    public CaptureRecord newRecord(ExecuteType type, String sql) {
        return newRecord(type, sql, 2);
    }

    /**
     * 创建采集记录（业务线程执行，必须保持轻量）：
     * <ol>
     *   <li>设置类型、SQL、推导操作类型；</li>
     *   <li>填充当前线程追踪上下文信息（traceId/story/lane/parent/seq/事务/连接等）；</li>
     *   <li>根据栈策略采集调用方；
     *       FULL：采集调用方并保留原始栈；CALLER：只解析调用方；ERROR_SLOW：只在错误或慢事件时带出栈；
     *       NONE：不采集栈；</li>
     *   <li>若开启 stackFilterEnabled，将原始栈压缩为精简栈并打 STACK_FILTER_V1 标签；</li>
     *   <li>记录本次创建开销采样用于状态统计。</li>
     * </ol>
     *
     * @param type            执行类型
     * @param sql             原始 SQL/命令/URL 等
     * @param callerSkipDepth 调用方栈需要跳过的深度
     * @return 新建的采集记录
     */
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

    /**
     * 压缩原始栈：保留首个帧、最多 12 个业务帧、每类框架边界各保留 1 帧，总扫描上限 128 帧；
     * 若未发现业务帧则额外保留前 5 个帧以免栈完全失真。用于降低高频采集的栈解析与传输开销。
     */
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

    /** 压缩栈时保留的代表性框架边界 */
    private static final String[] BOUNDARIES = {"org.springframework.transaction.", "java.util.concurrent.",
            "org.springframework.scheduling.", "org.apache.ibatis.", "com.zaxxer.", "org.springframework.data.redis.",
            "io.lettuce.", "feign.", "org.springframework.web.client."};

    /**
     * 结束一次采集：计算耗时（纳秒差转毫秒）、设置成功标记、失败时展开异常图，然后提交给 {@link #collect}。
     * 插件通常通过 {@code CaptureScope.close()} 间接调用本方法。
     */
    public void finish(CaptureRecord record, long startNanos, boolean success, Throwable error) {
        record.setCostMs((System.nanoTime() - startNanos) / 1_000_000);
        record.setSuccess(success);
        if (error != null) {
            record.markFailed(error);
        }
        collect(record);
    }

    /**
     * 从当前线程的 {@link RuntimeTraceContext} 填充链路字段：
     * trace/story/segment/lane/parentEventId（推进因果链）/methodEventId/请求信息/事务/连接/序号。
     * 无上下文时只设置 appName。
     */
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

    /**
     * 根据执行类型与 SQL 文本推导 operationType：
     * SQL 类型按前缀细分为 SELECT/INSERT/UPDATE/DELETE；TX 类型按文本区分
     * BEGIN/COMMIT/ROLLBACK_SAVEPOINT/ROLLBACK/TX；类型为空时仅根据 SQL 文本推断。
     */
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

    /**
     * 在后台消费者线程补全调用栈与来源证据：
     * 把 rawStackTrace 按策略转为 {@link StackFrame} 列表（ERROR_SLOW 策略仅在失败或慢事件时带出），
     * 逐帧解析本地源码绝对路径；补全 CallerInfo.filePath；构建 Caller V2 的 {@link SourceAnchorSet}；
     * 解析异常堆栈中的源码路径；最后清空 rawStackTrace 释放内存。
     * 源码路径解析是重活，刻意放在消费线程避免阻塞业务线程。
     */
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

    /** 为异常图中的每个栈帧解析源码绝对路径（无法解析时保留已有值） */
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