package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Behavior, implementation and metrics comparison between two builds. */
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
