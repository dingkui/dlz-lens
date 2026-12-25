package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 业务路由报告模型：只根据已观测到的完整运行时路由生成文档数据，包含入口、数据库/服务、仓储来源等描述。
 */
public class BusinessRouteReport {
    @Getter @Setter private long generatedAt = System.currentTimeMillis();
    @Getter @Setter private String buildId;
    @Getter @Setter private String coverage = "Observed COMPLETE routes only; missing routes or dependencies are not proof of absence. SQL table extraction is best effort, not a SQL parser.";
    @Getter @Setter private List<FamilyRoute> families = new ArrayList<>();

    public static class FamilyRoute {
        @Getter @Setter private String familyId;
        @Getter @Setter private String appName;
        @Getter @Setter private String method;
        @Getter @Setter private String endpoint;
        @Getter @Setter private String entryPoint;
        @Getter @Setter private List<ObservedRoute> routes = new ArrayList<>();
    }
    public static class ObservedRoute {
        @Getter @Setter private String storyTypeId;
        @Getter @Setter private String outcome;
        @Getter @Setter private long observationCount;
        @Getter @Setter private long firstSeen;
        @Getter @Setter private long lastSeen;
        @Getter @Setter private List<RouteStep> steps = new ArrayList<>();
    }
    public static class RouteStep {
        @Getter @Setter private String stepId;
        @Getter @Setter private String laneId;
        @Getter @Setter private String kind;
        @Getter @Setter private String operation;
        @Getter @Setter private String target;
        @Getter @Setter private List<String> parentStepIds = new ArrayList<>();
        @Getter @Setter private List<String> tables = new ArrayList<>();
        @Getter @Setter private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    }
}
