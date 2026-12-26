package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 业务路由服务：把“入口 → 观测到的因果路由 → 数据库/服务 → 仓储源码”组织为可读的业务路由说明（含 Markdown 输出），供业务目录与排障文档使用。
 */
public class BusinessRouteService {
    private static final Pattern TABLE = Pattern.compile("(?i)\\b(?:from|join|update|into)\\s+([`\\\"\\[]?[A-Za-z_][A-Za-z0-9_$]*[`\\\"\\]]?(?:\\.[`\\\"\\[]?[A-Za-z_][A-Za-z0-9_$]*[`\\\"\\]]?)?)");
    public BusinessRouteReport describe(StoryCatalog catalog, String familyId, String buildId) {
        Objects.requireNonNull(catalog, "catalog");
        synchronized (catalog) { return describeLocked(catalog, familyId, buildId); }
    }
    private BusinessRouteReport describeLocked(StoryCatalog catalog, String familyId, String buildId) {
        BusinessRouteReport report = new BusinessRouteReport(); report.setBuildId(buildId);
        Map<String, List<StoryRevision>> revisions = new LinkedHashMap<>();
        if (buildId != null && !buildId.isEmpty()) for (StoryRevision revision : catalog.getRevisionsByBuild(buildId)) revisions.computeIfAbsent(revision.getStoryTypeId(), ignored -> new ArrayList<>()).add(revision);
        for (StoryFamily family : catalog.getFamilies()) {
            if (familyId != null && !familyId.isEmpty() && !familyId.equals(family.getFamilyId())) continue;
            BusinessRouteReport.FamilyRoute familyRoute = new BusinessRouteReport.FamilyRoute();
            familyRoute.setFamilyId(family.getFamilyId()); familyRoute.setAppName(family.getAppName()); familyRoute.setEndpoint(family.getRouteTemplate()); familyRoute.setEntryPoint(family.getEntryPoint());
            String[] parts = family.getFamilyKey() == null ? new String[0] : family.getFamilyKey().split("\\|", -1);
            familyRoute.setMethod(parts.length > 2 ? parts[2] : "UNKNOWN");
            for (StoryType type : catalog.getTypesByFamily(family.getFamilyId())) {
                List<StoryRevision> observed = revisions.get(type.getStoryTypeId());
                if (buildId != null && !buildId.isEmpty() && observed == null) continue;
                BusinessRouteReport.ObservedRoute route = new BusinessRouteReport.ObservedRoute(); route.setStoryTypeId(type.getStoryTypeId()); route.setOutcome(type.getOutcome());
                route.setObservationCount(observed == null ? type.getObservationCount() : observed.stream().mapToLong(StoryRevision::getObservationCount).sum());
                route.setFirstSeen(observed == null ? type.getFirstSeen() : observed.stream().mapToLong(StoryRevision::getFirstSeen).min().orElse(0));
                route.setLastSeen(observed == null ? type.getLastSeen() : observed.stream().mapToLong(StoryRevision::getLastSeen).max().orElse(0));
                for (StoryStep step : type.getCanonicalSteps()) {
                    if (step.getToken() == null) continue;
                    BusinessRouteReport.RouteStep item = new BusinessRouteReport.RouteStep(); item.setStepId(step.getStepId()); item.setLaneId(step.getLaneId()); item.setParentStepIds(new ArrayList<>(step.getParentStepIds()));
                    String[] token = step.getToken().split("\\|", 3); item.setKind(token[0]); item.setOperation(token.length > 1 ? token[1] : ""); item.setTarget(token.length > 2 ? token[2] : "");
                    if (step.getToken().startsWith("LANE:")) { item.setKind("LANE"); item.setOperation(step.getToken().substring(5)); }
                    if ("SQL".equals(item.getKind())) item.setTables(tables(item.getTarget()));
                    SourceAnchorSet sources = SourceAnchorSet.empty();
                    if (observed == null) copyAnchors(sources, step.getSourceAnchors());
                    else for (StoryRevision revision : observed) copyAnchors(sources, revision.getStepSourceAnchors().get(step.getStepId()));
                    item.setSourceAnchors(sources); route.getSteps().add(item);
                }
                familyRoute.getRoutes().add(route);
            }
            if (!familyRoute.getRoutes().isEmpty()) report.getFamilies().add(familyRoute);
        }
        return report;
    }
    private void copyAnchors(SourceAnchorSet target, SourceAnchorSet source) {
        if (source != null) for (SourceAnchor anchor : source.getAnchors()) target.add(anchor);
    }
    public static List<String> tables(String sql) {
        Set<String> result = new LinkedHashSet<>(); Matcher matcher = TABLE.matcher(sql);
        while (matcher.find()) result.add(matcher.group(1).replaceAll("[`\\\"\\[\\]]", "")); return new ArrayList<>(result);
    }
    public String toMarkdown(BusinessRouteReport report) {
        StringBuilder out = new StringBuilder("# Lens 业务路线\n\n");
        out.append("构建：").append(safe(report.getBuildId() == null ? "全部观测构建" : report.getBuildId())).append("\n\n");
        out.append(safe(report.getCoverage())).append("\n\n");
        for (BusinessRouteReport.FamilyRoute family : report.getFamilies()) {
            out.append("## ").append(safe(family.getMethod())).append(' ').append(safe(family.getEndpoint())).append("\n\n入口：").append(safe(family.getEntryPoint())).append("\n\n");
            for (BusinessRouteReport.ObservedRoute route : family.getRoutes()) {
                out.append("### ").append(safe(route.getStoryTypeId())).append("\n\n结果：").append(safe(route.getOutcome())).append("；完整观测数：").append(route.getObservationCount()).append("\n\n");
                out.append("| 步骤 / 因果父步骤 | 操作 | 表 / 服务 | 源码 |\n| --- | --- | --- | --- |\n");
                for (BusinessRouteReport.RouteStep step : route.getSteps()) {
                    String target = step.getTables().isEmpty() ? step.getTarget() : String.join(", ", step.getTables());
                    List<String> sources = new ArrayList<>(); for (SourceAnchor anchor : step.getSourceAnchors().getAnchors()) {
                        String path = anchor.getRepoRelativePath() == null ? anchor.getFileName() : anchor.getRepoRelativePath();
                        sources.add((path == null ? anchor.getClassName() : path) + ":" + anchor.getLineNumber() + " " + (anchor.getMethodName() == null ? "" : anchor.getMethodName()));
                    }
                    out.append("| ").append(safe(step.getStepId() + " ← " + String.join(",", step.getParentStepIds()))).append(" | ").append(safe(step.getKind() + " " + step.getOperation())).append(" | ").append(safe(target)).append(" | ").append(safe(String.join("; ", sources))).append(" |\n");
                }
                out.append('\n');
            }
        }
        return out.toString();
    }
    private String safe(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("|", "&#124;").replace("`", "&#96;").replace("[", "&#91;").replace("]", "&#93;").replace("\r", " ").replace("\n", " ");
    }
}
