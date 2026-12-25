package com.dlz.lens.protocol.plugin;

/**
 * 上下文快照：某一时刻追踪上下文的不可变拷贝，用于跨线程传递或跨边界恢复链路信息。
 *
 * <p>典型用法：在提交异步任务前调用 {@link CaptureContexts#capture()} 获取快照，
 * 在工作线程中通过 {@link CaptureContexts#activate(ContextSnapshot)} 或
 * {@link CaptureContexts#replay(ContextSnapshot)} 将快照恢复为当前线程上下文，
 * 从而让异步执行的事件也能关联到原始链路。</p>
 */
public interface ContextSnapshot {
    /** 快照时的分布式 Trace ID */
    String getTraceId();

    /** 快照时的故事实例 ID */
    String getStoryInstanceId();

    /** 快照时的分段 ID */
    String getSegmentId();

    /** 快照时的 lane ID */
    String getLaneId();

    /** 快照时的入站请求 URL */
    String getRequestUrl();

    /** 快照时的入站请求方法 */
    String getRequestMethod();

    /** 快照时的 trace 内序号 */
    int getSeq();

    /** 快照时的链路开始时间（毫秒时间戳） */
    long getStartTime();

    /** 快照时的链路开始时间（纳秒值） */
    long getStartNanos();

    /**
     * 标记该快照对应的上下文已处理完毕（通常用于减少活跃异步计数等收尾逻辑）。
     */
    void complete();
}