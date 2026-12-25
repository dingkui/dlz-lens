package com.dlz.lens.protocol.model;

/**
 * 触发类型枚举：描述一次执行（一次入站请求/任务）的来源。
 *
 * <p>注意：单个出站 IO 事件（SQL/HTTP 等）使用独立的 {@link ExecuteType}，
 * 本枚举用于请求/轨迹级别，标识这条链路是被什么方式触发的。</p>
 */
public enum TriggerType {
    /** HTTP 接口请求触发 */
    HTTP,
    /** 定时任务调度触发 */
    SCHEDULED,
    /** 消息（如 Kafka/RocketMQ 消息）触发 */
    MESSAGE,
    /** 队列消费触发 */
    QUEUE,
    /** 内部事件触发 */
    EVENT,
    /** 人工手动触发 */
    MANUAL
}