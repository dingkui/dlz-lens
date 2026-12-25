package com.dlz.lens.client.transport;

import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.TraceCompletion;

/**
 * Client 端投递边界：接收已脱敏事件与完成事实，负责异步发送/落盘。
 *
 * <p>实现约束：</p>
 * <ul>
 *   <li>调用方式必须非阻塞（不能阻塞业务线程）；后台线程负责网络与磁盘 IO；</li>
 *   <li>{@link #canCollect()} 返回 false 时上层会视为未启动，暂停新事件采集；</li>
 *   <li>诊断接口提供队列大小、丢弃数、状态等用于管理/状态页展示。</li>
 * </ul>
 *
 * <p>默认实现为 {@link RemoteHttpEventTransport}。</p>
 */
public interface EventTransport extends AutoCloseable {
    /** 当前是否还能接收新事件（缓冲/队列未满且运行中） */
    default boolean canCollect() { return true; }
    /** 发布一条已采集事件（非阻塞） */
    void publish(EventRecord record);
    /** 提交一条链路完成事实（非阻塞） */
    void complete(TraceCompletion completion);
    /** 累计丢弃数量 */
    default long getDroppedCount() { return 0; }
    /** 当前队列积压数量 */
    default int getQueueSize() { return 0; }
    /** 传输诊断信息（默认队列大小、丢弃数与 UNKNOWN 状态） */
    default java.util.Map<String, Object> getDiagnostics() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("queueSize", getQueueSize()); result.put("droppedCount", getDroppedCount());
        result.put("state", "UNKNOWN"); return result;
    }
    /** 关闭传输并释放资源 */
    @Override default void close() { }
}