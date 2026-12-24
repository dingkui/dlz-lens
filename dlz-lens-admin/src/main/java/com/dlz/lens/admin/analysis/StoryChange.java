package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** One explainable lineage/diff result. */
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
