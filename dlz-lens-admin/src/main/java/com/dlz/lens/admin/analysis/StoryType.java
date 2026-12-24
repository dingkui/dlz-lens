package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.SourceAnchorSet;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Exact deterministic behavior variant under one StoryFamily. */
@Getter
public class StoryType implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private String storyTypeId;
    @Setter private String familyId;
    @Setter private String pathHash;
    @Setter private String variantHash;
    @Setter private String outcome;
    @Setter private List<String> canonicalTokens = new ArrayList<>();
    private List<StoryStep> canonicalSteps = new ArrayList<>();
    @Setter private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    @Setter private String sampleStoryInstanceId;
    @Setter private long observationCount;
    @Setter private long errorCount;
    @Setter private long firstSeen;
    @Setter private long lastSeen;

    public void setCanonicalSteps(List<StoryStep> canonicalSteps) {
        this.canonicalSteps = canonicalSteps == null ? new ArrayList<>() : canonicalSteps;
    }
}
