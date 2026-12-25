package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.StoryCompleteness;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单次请求故事的编译结果（约定不可变）：包含编译出的规范步骤、发现、指标、查询变体统计/签名、场景标签等，是 Catalog 归并的最小输入单位。
 */
@Getter
public class StoryObservation implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private String storyInstanceId;
    @Setter private String distributedTraceId;
    @Setter private String familyId;
    @Setter private String familyKey;
    @Setter private String storyTypeId;
    @Setter private String pathHash;
    @Setter private String variantHash;
    @Setter private String implementationHash;
    @Setter private String outcome;
    @Setter private List<String> canonicalTokens = new ArrayList<>();
    private List<StoryStep> canonicalSteps = new ArrayList<>();
    private List<StoryFinding> findings = new ArrayList<>();
    private Map<String, Long> metrics = new LinkedHashMap<>();
    private Map<String, Long> queryVariantCounts = new LinkedHashMap<>();
    private Map<String, String> queryVariantSignatures = new LinkedHashMap<>();
    @Setter private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    @Setter private BuildIdentity buildIdentity;
    @Setter private StoryCompleteness completeness;
    @Setter private boolean baselineEligible;
    @Setter private String rejectionReason;
    @Setter private long observedAt;
    @Setter private long durationMs;
    @Setter private boolean error;
    private String scenario = "";
    private String inputLabel = "";
    private String environment = "";

    public void setCanonicalSteps(List<StoryStep> canonicalSteps) {
        this.canonicalSteps = canonicalSteps == null ? new ArrayList<>() : canonicalSteps;
    }
    public void setFindings(List<StoryFinding> findings) {
        this.findings = findings == null ? new ArrayList<>() : findings;
    }
    public void setMetrics(Map<String, Long> metrics) {
        this.metrics = metrics == null ? new LinkedHashMap<>() : metrics;
    }
    public void setQueryVariantCounts(Map<String, Long> queryVariantCounts) {
        this.queryVariantCounts = queryVariantCounts == null ? new LinkedHashMap<>() : queryVariantCounts;
    }
    public void setQueryVariantSignatures(Map<String, String> queryVariantSignatures) {
        this.queryVariantSignatures = queryVariantSignatures == null ? new LinkedHashMap<>() : queryVariantSignatures;
    }
    public void setScenario(String value) { scenario = value == null ? "" : value; }
    public void setInputLabel(String value) { inputLabel = value == null ? "" : value; }
    public void setEnvironment(String value) { environment = value == null ? "" : value; }
}
