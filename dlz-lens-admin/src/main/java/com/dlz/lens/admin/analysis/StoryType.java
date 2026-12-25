package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Story 家族下的精确确定性行为变体：由规范 token 序列、变体/路径哈希、结果类型、规范步骤、来源锚点与观测计数组成。
 *
 * <p>同一 Type 代表完全相同的行为路径；计数与耗时只作为统计信息。</p>
 */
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
