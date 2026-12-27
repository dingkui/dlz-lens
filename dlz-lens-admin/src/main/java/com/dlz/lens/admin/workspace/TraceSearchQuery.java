package com.dlz.lens.admin.workspace;

import lombok.Getter;
import lombok.Setter;

/**
 * 有界请求搜索条件：包含 storyType/instance/entry/path、环境、代表样本、分布式 trace、触发类型、关键字、端点、方法、状态、发现、构建、应用、完整性、耗时范围、时间范围与分页参数；过滤始终先于分页。
 */
@Getter
@Setter
public class TraceSearchQuery {
    private String storyInstanceId;
    private String storyId;
    private String issueKey;
    private String tableKey;
    private String tableName;
    private String sqlKeyword;
    private String dataSource;
    private String operation;
    private boolean favoriteOnly;
    private boolean includeOptions;
    private Long sinceWatermark;
    private String storyTypeId;
    private String instanceId;
    private String entryId;
    private String pathId;
    private String environment;
    private boolean representative;
    private String distributedTraceId;
    private String triggerType;
    private String keyword;
    private String endpoint;
    private String method;
    private String status;
    private String finding;
    private String buildId;
    private String appName;
    private String completeness;
    private Long minDurationMs;
    private Long maxDurationMs;
    private Long from;
    private Long to;
    private int offset;
    private int limit = 50;
}
