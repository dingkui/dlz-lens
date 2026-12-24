package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.model.BuildIdentity;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** Versioned agent-to-server batch. Event IDs make retries safe for an at-least-once transport. */
@Getter
public class EventBatch implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int SCHEMA_VERSION = 2;
    @Setter private int schemaVersion = SCHEMA_VERSION;
    @Setter private BuildIdentity buildIdentity;
    @Setter private String appName;
    @Setter private String instanceId;
    @Setter private String bootId;
    @Setter private long batchSequence;
    @Setter private long statusObservedAt;
    private java.util.Map<String, String> integrations = new java.util.LinkedHashMap<>();
    public void setIntegrations(java.util.Map<String, String> value) { integrations = value == null ? new java.util.LinkedHashMap<>() : value; }
    private List<EventRecord> events = new ArrayList<>();
    private List<TraceCompletion> completions = new ArrayList<>();

    public void setEvents(List<EventRecord> events) { this.events = events == null ? new ArrayList<>() : events; }
    public void setCompletions(List<TraceCompletion> completions) { this.completions = completions == null ? new ArrayList<>() : completions; }
}
