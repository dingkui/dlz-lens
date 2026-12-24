package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Observed transaction boundary, explicitly distinguishes missing BEGIN/COMMIT evidence. */
@Getter
@Setter
public class StoryTransactionScope implements Serializable {
    private static final long serialVersionUID = 1L;
    private String transactionId;
    private long startedAt;
    private long endedAt;
    private boolean beginObserved;
    private boolean completionObserved;
    private List<String> eventIds = new ArrayList<>();
    private boolean eventIdsTruncated;
}
