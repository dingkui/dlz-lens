package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.SourceAnchorSet;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** A canonical causal step. Repeat counts are metrics and never enter path identity. */
@Getter
public class StoryStep implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private String stepId;
    @Setter private String laneId;
    @Setter private String token;
    private List<String> parentStepIds = new ArrayList<>();
    @Setter private long occurrenceCount = 1;
    @Setter private long totalDurationMs;
    @Setter private long maxDurationMs;
    private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();

    public void setParentStepIds(List<String> parentStepIds) {
        this.parentStepIds = parentStepIds == null ? new ArrayList<>() : new ArrayList<>(parentStepIds);
    }
    public void setSourceAnchors(SourceAnchorSet sourceAnchors) {
        this.sourceAnchors = sourceAnchors == null ? SourceAnchorSet.empty() : sourceAnchors;
    }
}
