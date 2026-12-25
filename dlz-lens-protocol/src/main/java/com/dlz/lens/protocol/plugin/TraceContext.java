package com.dlz.lens.protocol.plugin;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 追踪上下文接口：描述一次请求/任务在当前线程中的链路状态。
 *
 * <p>由运行时实现（如 Starter 模块）提供具体实现，插件只通过该接口读取与更新：
 * 序号、因果链、事务、Trace/故事/分段/lane 标识、请求入口信息以及耗时统计等。</p>
 *
 * <p>用法：通过 {@link CaptureContexts#current()} 获取当前上下文；
 * 插件在采集事件时从中读取 traceId、storyInstanceId 等信息填充 {@code EventRecord}。
 * 实现需保证线程内隔离（通常基于 ThreadLocal）。</p>
 */
public interface TraceContext {
    /** 获取并自增当前 trace 内的事件序号 */
    int nextSeq();

    /**
     * 推进因果链：将给定事件 ID 设为当前 lane 的最新因果父节点。
     *
     * @param eventId 最新事件的 ID
     * @return 推进前的父事件 ID（即该事件的直接父节点，作为其 parentEventId）
     */
    String advanceCausalChain(String eventId);

    /** 当前链路累计耗时（毫秒） */
    long totalCostMs();

    /**
     * 开启一个事务上下文（支持嵌套）。
     *
     * @param txId 事务 ID
     * @return 开启事务后的上下文实例
     */
    TraceContext startTransaction(String txId);

    /** 结束当前事务上下文（与 startTransaction 成对调用） */
    void endTransaction();

    /** 获取分布式 Trace ID */
    String getTraceId();

    /** 设置分布式 Trace ID */
    void setTraceId(String traceId);

    /** 获取当前进程内一次入站请求的故事实例 ID */
    String getStoryInstanceId();

    /** 设置故事实例 ID */
    void setStoryInstanceId(String storyInstanceId);

    /** 获取当前应用/进程片段 ID */
    String getSegmentId();

    /** 设置分段 ID */
    void setSegmentId(String segmentId);

    /** 获取当前执行 lane ID（异步任务有独立 lane） */
    String getLaneId();

    /** 设置执行 lane ID */
    void setLaneId(String laneId);

    /** 获取入站请求 URL */
    String getRequestUrl();

    /** 设置入站请求 URL */
    void setRequestUrl(String requestUrl);

    /** 获取入站请求方法（GET/POST 等） */
    String getRequestMethod();

    /** 设置入站请求方法 */
    void setRequestMethod(String requestMethod);

    /** 获取匹配到的路由模板（如 /orders/{id}） */
    String getRouteTemplate();

    /** 设置路由模板 */
    void setRouteTemplate(String routeTemplate);

    /** 获取入站入口类名 */
    String getEntryClassName();

    /** 设置入站入口类名 */
    void setEntryClassName(String entryClassName);

    /** 获取入站入口方法名 */
    String getEntryMethodName();

    /** 设置入站入口方法名 */
    void setEntryMethodName(String entryMethodName);

    /** 获取当前事务 ID，null 表示当前不在事务中 */
    String getTransactionId();

    /** 设置当前事务 ID */
    void setTransactionId(String transactionId);

    /** 获取序号计数器（供需要原子递增的场景直接使用） */
    AtomicInteger getSeq();

    /** 当前活跃的异步任务数量 */
    int getActiveAsyncCount();

    /** 获取链路开始时间（毫秒时间戳） */
    long getStartTime();

    /** 设置链路开始时间（毫秒时间戳） */
    void setStartTime(long startTime);

    /** 获取链路开始时间（System.nanoTime 纳秒值，用于精确耗时计算） */
    long getStartNanos();

    /** 设置链路开始时间（纳秒值） */
    void setStartNanos(long startNanos);

    /** 获取连接 ID */
    String getConnectionId();

    /** 设置连接 ID */
    void setConnectionId(String connectionId);
}