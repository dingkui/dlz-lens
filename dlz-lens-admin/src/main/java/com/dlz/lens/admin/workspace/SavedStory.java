package com.dlz.lens.admin.workspace;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.model.RequestTrace;

/** Portable evidence snapshot, independent of the recent-request ring buffer. */
@Getter
@Setter
public class SavedStory {
    private int schemaVersion = 1;
    private String savedId;
    private String title;
    private long savedAt;
    private BuildIdentity build;
    private RequestTrace instance;
}
