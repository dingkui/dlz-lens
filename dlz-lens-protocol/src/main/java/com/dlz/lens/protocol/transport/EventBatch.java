package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.model.BuildIdentity;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 带版本号的 Agent 到 Server 上报批次（信封）。
 *
 * <p>包含批次元信息（构建身份、应用/实例/启动标识、批次序号、集成状态）、
 * 事件列表以及链路完成记录列表。每条事件自带唯一 ID，
 * 因此即使传输层采用“至少一次”语义，服务端也能据此幂等去重、安全重试。</p>
 *
 * <p>列表字段的 setter 会对 null 做兜底转为空列表，避免反序列化后出现 null 集合。</p>
 */
@Getter
public class EventBatch implements Serializable {
    private static final long serialVersionUID = 1L;
    /** 当前协议模式版本号 */
    public static final int SCHEMA_VERSION = 2;
    /** 批次模式版本，默认当前版本 */
    @Setter private int schemaVersion = SCHEMA_VERSION;
    /** 产生本批次的代码/环境构建身份 */
    @Setter private BuildIdentity buildIdentity;
    /** 应用名称 */
    @Setter private String appName;
    /** 应用实例 ID（区分同一应用的多个实例） */
    @Setter private String instanceId;
    /** 进程启动标识（一次运行周期内保持不变） */
    @Setter private String bootId;
    /** 批次序号（同一 bootId 内单调递增） */
    @Setter private long batchSequence;
    /** 状态采集时间戳（毫秒） */
    @Setter private long statusObservedAt;
    /** 各插件/集成的状态映射（插件 ID -> 状态描述） */
    private java.util.Map<String, String> integrations = new java.util.LinkedHashMap<>();
    /** 设置集成状态映射，传入 null 时清空为空 Map */
    public void setIntegrations(java.util.Map<String, String> value) { integrations = value == null ? new java.util.LinkedHashMap<>() : value; }
    /** 本批次携带的 IO 事件记录列表 */
    private List<EventRecord> events = new ArrayList<>();
    /** 本批次携带的请求完成记录列表 */
    private List<TraceCompletion> completions = new ArrayList<>();

    /** 设置事件列表，传入 null 时转为空列表 */
    public void setEvents(List<EventRecord> events) { this.events = events == null ? new ArrayList<>() : events; }
    /** 设置链路完成记录列表，传入 null 时转为空列表 */
    public void setCompletions(List<TraceCompletion> completions) { this.completions = completions == null ? new ArrayList<>() : completions; }
}