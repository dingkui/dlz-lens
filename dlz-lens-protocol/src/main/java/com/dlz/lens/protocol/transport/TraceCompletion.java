package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.TriggerType;

import com.dlz.lens.protocol.model.ExceptionDetail;

import java.io.Serializable;
import java.util.List;

/**
 * 链路完成记录：一次入站请求处理结束时，由 Agent 上报给 Lens Server 的脱敏汇总信息。
 *
 * <p>与逐条 IO 事件不同，它描述的是整次请求的维度：触发方式、入口与路由、
 * 起止时间与总耗时、HTTP 状态、整体异常（含异常图）以及被丢弃的事件数等，
 * 用于服务端标记故事（story）已结束并做整体聚合。</p>
 */
public class TraceCompletion implements Serializable {
    private static final long serialVersionUID = 1L;
    /** 分布式 Trace ID */
    @Getter @Setter private String traceId;
    /** 故事实例 ID（一次入站请求在当前进程中的唯一标识） */
    @Getter @Setter private String storyInstanceId;
    /** 应用/进程分段 ID */
    @Getter @Setter private String segmentId;
    /** 请求 URL */
    @Getter @Setter private String requestUrl;
    /** 请求方法（GET/POST 等） */
    @Getter @Setter private String requestMethod;
    /** 触发类型（如 HTTP、SCHEDULED 等） */
    @Setter private TriggerType triggerType;

    /**
     * 获取触发类型；为 null 时不参与 JSON 序列化（NON_NULL），兼容旧协议。
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public TriggerType getTriggerType() { return triggerType; }

    /** 匹配到的路由模板（如 /orders/{id}） */
    @Getter @Setter private String routeTemplate;
    /** 入站入口类名 */
    @Getter @Setter private String entryClassName;
    /** 入站入口方法名 */
    @Getter @Setter private String entryMethodName;
    /** 请求开始时间戳（毫秒） */
    @Getter @Setter private long startTime;
    /** 请求结束时间戳（毫秒） */
    @Getter @Setter private long endTime;
    /** 总耗时（毫秒） */
    @Getter @Setter private long totalCostMs;
    /** 响应 HTTP 状态码，0 表示未知/非 HTTP */
    @Getter @Setter private int httpStatus;
    /** 请求整体失败时的异常类型 */
    @Getter @Setter private String errorType;
    /** 请求整体失败时的异常消息 */
    @Getter @Setter private String errorMessage;
    /** 有界的异常图（含 cause 与 suppressed） */
    @Getter @Setter private List<ExceptionDetail> exceptionDetails;
    /** 异常图是否被截断 */
    @Getter @Setter private boolean exceptionTruncated;
    /** 因队列溢出/限流等原因被丢弃的事件数量（恒为非负） */
    @Getter private int droppedEventCount;
    /** 场景标签（如压测/回放场景标识） */
    @Getter @Setter private String scenario;
    /** 输入标签（区分不同输入来源） */
    @Getter @Setter private String inputLabel;
    /** 环境标签 */
    @Getter @Setter private String environmentLabel;

    /**
     * 设置被丢弃的事件数量，负值会被归零，保证计数合法性。
     *
     * @param droppedEventCount 丢弃事件数
     */
    public void setDroppedEventCount(int droppedEventCount) { this.droppedEventCount = Math.max(0, droppedEventCount); }
}