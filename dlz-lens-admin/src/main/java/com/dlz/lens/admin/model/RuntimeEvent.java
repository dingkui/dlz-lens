package com.dlz.lens.admin.model;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 稳定的 Event V2 查询视图：由旧 {@link SqlRecord} 适配而来，对外（REST/MCP/导出）提供结构化字段（事件 ID、链路标识、耗时、类型/操作/目标、来源锚点与属性 Map），SCHEMA_VERSION=2。
 */
@Getter
@Setter
public class RuntimeEvent implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int SCHEMA_VERSION = 2;

    private int schemaVersion = SCHEMA_VERSION;
    private String eventId;
    private String distributedTraceId;
    private String storyInstanceId;
    private String segmentId;
    private String parentEventId;
    private String laneId;
    private int sequence;
    private long startedAtEpochMs;
    private long durationMs;
    private String kind;
    private String operation;
    private String target;
    private boolean success;
    private String errorType;
    private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    private Map<String, String> attributes = new LinkedHashMap<>();

    public static RuntimeEvent from(SqlRecord record) {
        RuntimeEvent event = new RuntimeEvent();
        event.eventId = record.getId();
        event.distributedTraceId = record.getTraceId();
        event.storyInstanceId = record.getStoryInstanceId();
        event.segmentId = record.getSegmentId();
        event.parentEventId = record.getParentEventId();
        event.laneId = record.getLaneId();
        event.sequence = record.getSeqInTrace();
        event.startedAtEpochMs = record.getTimestamp();
        event.durationMs = Math.max(0, record.getCostMs());
        event.kind = record.getType() == null ? "IO" : record.getType().name();
        event.operation = record.getOperationType();
        event.target = record.getSql();
        event.success = record.isSuccess();
        event.errorType = record.getErrorType();
        event.sourceAnchors = record.getSourceAnchors() == null ? SourceAnchorSet.empty() : record.getSourceAnchors();
        if (record.getDataSourceName() != null) event.attributes.put("dataSource", record.getDataSourceName());
        if (record.getMapperLocation() != null && record.getMapperLocation().getStatementId() != null) {
            event.attributes.put("mybatis.statementId", record.getMapperLocation().getStatementId());
        }
        if (record.getFrameworkOwner() != null) event.attributes.put("framework.owner", record.getFrameworkOwner());
        if (record.getFrameworkMethod() != null) event.attributes.put("framework.method", record.getFrameworkMethod());
        if (record.getFrameworkRouteTemplate() != null) {
            event.attributes.put("framework.routeTemplate", record.getFrameworkRouteTemplate());
        }
        return event;
    }

}
