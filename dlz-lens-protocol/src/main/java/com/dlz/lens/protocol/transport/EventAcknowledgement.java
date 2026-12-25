package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 事件确认回执：服务端对 Agent 一次上报批次（{@link EventBatch}）的响应。
 *
 * <p>用于告知 Agent 本批次的接收结果（接受/重复/拒绝数量）以及是否已持久化，
 * 便于 Agent 决定是否重试或调整发送节奏。实现 {@link Serializable} 以支持网络传输。</p>
 */
@Getter
@Setter
public class EventAcknowledgement implements Serializable {
    private static final long serialVersionUID = 1L;
    /** Agent 启动标识（bootId），用于服务端识别本次进程运行周期 */
    private String bootId;
    /** 本批次是否已可靠持久化 */
    private boolean durable;
    /** 对应批次的序号 */
    private long batchSequence;
    /** 成功接收的事件数量 */
    private int acceptedCount;
    /** 因事件 ID 已存在而判定为重复、未重复入库的数量 */
    private int duplicateCount;
    /** 被服务端拒绝（校验失败等）的数量 */
    private int rejectedCount;
    /** 服务端生成回执的时间戳（毫秒） */
    private long serverTime = System.currentTimeMillis();
    /** 建议 Agent 在此毫秒数之后再重试/上报（限流或退避） */
    private long retryAfterMs;

}