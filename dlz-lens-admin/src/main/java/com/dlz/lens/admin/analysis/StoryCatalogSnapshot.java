package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Persistence boundary; keeps Story Engine independent of a concrete database. */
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
