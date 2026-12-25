package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 某个 StoryType 在特定构建/环境（修订）下的观测聚合：累计观测数、错误数、耗时分布（metricTotals/maximums）、Finding 与查询变体计数、来源锚点、各标签队列 CohortMetrics 与步骤来源锚点。
 *
 * <p>平均耗时与 P95 为只读派生属性（由各 cohort 直方图合并计算），不参与反序列化写入。</p>
 */
@Getter
public class StoryRevision implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private String revisionId;
    @Setter private String storyTypeId;
    @Setter private String familyId;
    @Setter private String buildId;
    @Setter private String normalizerVersion;
    @Setter private String implementationHash;
    @Setter private long observationCount;
    @Setter private long errorCount;
    @Setter private long totalDurationMs;
    @Setter private long maxDurationMs;
    @Setter private long firstSeen;
    @Setter private long lastSeen;
    private Map<String, Long> metricTotals = new LinkedHashMap<>();
    private Map<String, Long> metricMaximums = new LinkedHashMap<>();
    private Map<String, Long> findingObservationCounts = new LinkedHashMap<>();
    private Map<String, Long> queryVariantCounts = new LinkedHashMap<>();
    private Map<String, String> queryVariantSignatures = new LinkedHashMap<>();
    private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    @Setter private String appName;
    private Map<String, StoryCohortMetrics> cohorts = new LinkedHashMap<>();
    @Setter private long cohortOverflowCount;
    private Map<String, SourceAnchorSet> stepSourceAnchors = new LinkedHashMap<>();
    public void setStepSourceAnchors(Map<String, SourceAnchorSet> value) { stepSourceAnchors = value == null ? new LinkedHashMap<>() : value; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public long getAverageDurationMs() { return observationCount == 0 ? 0 : totalDurationMs / observationCount; }
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public long getP95DurationMs() {
        StoryCohortMetrics all = new StoryCohortMetrics();
        for (StoryCohortMetrics cohort : cohorts.values()) all.merge(cohort);
        return all.getP95DurationMs();
    }
    public void setCohorts(Map<String, StoryCohortMetrics> value) { cohorts = value == null ? new LinkedHashMap<>() : value; }
    public void setMetricTotals(Map<String, Long> metricTotals) {
        this.metricTotals = metricTotals == null ? new LinkedHashMap<>() : metricTotals;
    }
    public void setMetricMaximums(Map<String, Long> metricMaximums) {
        this.metricMaximums = metricMaximums == null ? new LinkedHashMap<>() : metricMaximums;
    }
    public void setFindingObservationCounts(Map<String, Long> findingObservationCounts) {
        this.findingObservationCounts = findingObservationCounts == null ? new LinkedHashMap<>() : findingObservationCounts;
    }
    public void setQueryVariantCounts(Map<String, Long> queryVariantCounts) {
        this.queryVariantCounts = queryVariantCounts == null ? new LinkedHashMap<>() : queryVariantCounts;
    }
    public void setQueryVariantSignatures(Map<String, String> queryVariantSignatures) {
        this.queryVariantSignatures = queryVariantSignatures == null ? new LinkedHashMap<>() : queryVariantSignatures;
    }
    public void setSourceAnchors(SourceAnchorSet sourceAnchors) {
        this.sourceAnchors = sourceAnchors == null ? SourceAnchorSet.empty() : sourceAnchors;
    }
}
