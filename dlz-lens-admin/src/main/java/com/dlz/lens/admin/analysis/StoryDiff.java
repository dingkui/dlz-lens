package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 两个构建之间的 Story 差异模型：包含前后 buildId、是否可比及原因、变更列表。差异从行为、实现、指标三个层面描述。
 */
@Getter
@Setter
public class StoryDiff implements Serializable {
    private static final long serialVersionUID = 1L;
    private String beforeBuildId;
    private String afterBuildId;
    private boolean comparable = true;
    private String comparabilityReason;
    private List<StoryChange> changes = new ArrayList<>();

}
