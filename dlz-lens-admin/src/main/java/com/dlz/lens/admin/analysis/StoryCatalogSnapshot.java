package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Story 目录持久化快照（序列化边界）：保存 schema 版本、families、types、revisions、已观测实例和已接收批次列表，使 StoryEngine 与具体数据库解耦。
 */
@Getter
@Setter
public class StoryCatalogSnapshot implements Serializable {
    private static final long serialVersionUID = 1L;
    private int schemaVersion = 1;
    private List<StoryFamily> families = new ArrayList<>();
    private List<StoryType> types = new ArrayList<>();
    private List<StoryRevision> revisions = new ArrayList<>();
    private List<String> observedInstances = new ArrayList<>();
    private List<String> acceptedBatches = new ArrayList<>();

}
