package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Story 诊断发现：附着在规范步骤上的可复现诊断事实。
 *
 * <p>包含类型（FindingKind）、严重级别、token、发生次数与耗时、来源锚点、精确事件证据、事务范围与事务 ID、耗时贡献比例及说明文字；证据过长时置 evidenceTruncated。发现本身可聚合进 Type 指标，但不复制具体事件引用进类型身份。</p>
 */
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
