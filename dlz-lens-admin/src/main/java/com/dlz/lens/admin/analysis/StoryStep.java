package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 规范因果步骤：属于某个 lane 的事件 token 及父步骤关系、重复次数与耗时统计、来源锚点。
 *
 * <p>重复次数仅作为指标记录，绝不进入路径身份，保证循环次数变化不产生新的 Story Type。</p>
 */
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
