package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 单条可解释的谱系/差异结果：包含谱系类型、前后 StoryType、相似度、首个差异位置及对应 token、行为/实现/指标是否变化、前后耗时与错误率、前后来源锚点、指标变化列表、新增/解决的 Finding 列表。用于展示“为什么认为这两个版本有变化”。
 */
@Getter
public class StoryChange implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private LineageKind lineageKind;
    @Setter private String familyId;
    @Setter private String beforeStoryTypeId;
    @Setter private String afterStoryTypeId;
    @Setter private double similarity;
    @Setter private int firstDivergenceIndex = -1;
    @Setter private String beforeToken;
    @Setter private String afterToken;
    @Setter private boolean behaviorChanged;
    @Setter private boolean implementationChanged;
    @Setter private boolean metricsChanged;
    @Setter private long beforeAverageDurationMs;
    @Setter private long afterAverageDurationMs;
    @Setter private double beforeErrorRate;
    @Setter private double afterErrorRate;
    private SourceAnchorSet beforeSourceAnchors = SourceAnchorSet.empty();
    private SourceAnchorSet afterSourceAnchors = SourceAnchorSet.empty();
    private List<StoryMetricChange> metricChanges = new ArrayList<>();
    private List<String> addedFindings = new ArrayList<>();
    private List<String> resolvedFindings = new ArrayList<>();

    public void setBeforeSourceAnchors(SourceAnchorSet value) {
        this.beforeSourceAnchors = value == null ? SourceAnchorSet.empty() : value;
    }
    public void setAfterSourceAnchors(SourceAnchorSet value) {
        this.afterSourceAnchors = value == null ? SourceAnchorSet.empty() : value;
    }
    public void setMetricChanges(List<StoryMetricChange> value) {
        this.metricChanges = value == null ? new ArrayList<>() : value;
    }
    public void setAddedFindings(List<String> value) {
        this.addedFindings = value == null ? new ArrayList<>() : value;
    }
    public void setResolvedFindings(List<String> value) {
        this.resolvedFindings = value == null ? new ArrayList<>() : value;
    }
}
