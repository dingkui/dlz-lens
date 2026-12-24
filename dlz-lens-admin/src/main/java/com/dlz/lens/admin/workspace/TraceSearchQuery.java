package com.dlz.lens.admin.workspace;

import lombok.Getter;
import lombok.Setter;

/** Bounded request search. Filtering always precedes pagination. */
@Getter
@Setter
public class TraceSearchQuery {
    private String storyTypeId;
    private String instanceId;
    private String entryId;
    private String pathId;
    private String environment;
    private boolean representative;
    private String distributedTraceId;
    private String triggerType;
    private String keyword;
    private String endpoint;
    private String method;
    private String status;
    private String finding;
    private String buildId;
    private String appName;
    private String completeness;
    private Long minDurationMs;
    private Long maxDurationMs;
    private Long from;
    private Long to;
    private int offset;
    private int limit = 50;
}
