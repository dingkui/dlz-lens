package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/** Serializable report; INCONCLUSIVE means missing or mismatched evidence, not a pass. */
public class StoryAcceptanceReport {
    @Getter @Setter private String status = "PASS";
    @Getter @Setter private long generatedAt = System.currentTimeMillis();
    @Getter @Setter private StoryAcceptanceRequest request;
    @Getter @Setter private StoryDiff diff;
    @Getter @Setter private List<RuleResult> results = new ArrayList<>();
    @Getter @Setter private List<String> notes = new ArrayList<>();

    public static class RuleResult {
        @Getter @Setter private String familyId;
        @Getter @Setter private String rule;
        @Getter @Setter private String status;
        @Getter @Setter private String reason;
        @Getter @Setter private double beforeValue;
        @Getter @Setter private double afterValue;
        @Getter @Setter private double allowedIncrease;
        @Getter @Setter private long beforeSamples;
        @Getter @Setter private long afterSamples;
    }
}
