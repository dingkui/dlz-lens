package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.SourceAnchorSet;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** One reproducible diagnostic fact attached to a canonical story step. */
@Getter
public class StoryFinding implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private FindingKind kind;
    @Setter private String key;
    @Setter private String severity;
    @Setter private String token;
    @Setter private long occurrenceCount;
    @Setter private long totalDurationMs;
    private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    private List<StoryFindingEvidence> evidence = new ArrayList<>();
    private List<String> transactionIds = new ArrayList<>();
    @Setter private long transactionStartedAt;
    @Setter private long transactionEndedAt;
    @Setter private double durationContributionRatio;
    @Setter private String durationContributionBasis = "sum of captured event durations; overlapping operations are not deduplicated";
    @Setter private String explanation;
    @Setter private boolean evidenceTruncated;
    private List<StoryTransactionScope> transactionScopes = new ArrayList<>();
    public void setTransactionScopes(List<StoryTransactionScope> value) { transactionScopes = value == null ? new ArrayList<>() : value; }
    public void setEvidence(List<StoryFindingEvidence> value) { evidence = value == null ? new ArrayList<>() : value; }
    public void setTransactionIds(List<String> value) { transactionIds = value == null ? new ArrayList<>() : value; }

    public void setSourceAnchors(SourceAnchorSet sourceAnchors) {
        this.sourceAnchors = sourceAnchors == null ? SourceAnchorSet.empty() : sourceAnchors;
    }
}
