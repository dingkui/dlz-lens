package com.dlz.lens.protocol.transport;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.TriggerType;

import com.dlz.lens.protocol.model.ExceptionDetail;

import java.io.Serializable;
import java.util.List;

/** A sanitized inbound-request completion sent from an agent to Lens Server. */
public class TraceCompletion implements Serializable {
    private static final long serialVersionUID = 1L;
    @Getter @Setter private String traceId;
    @Getter @Setter private String storyInstanceId;
    @Getter @Setter private String segmentId;
    @Getter @Setter private String requestUrl;
    @Getter @Setter private String requestMethod;
    @Setter private TriggerType triggerType;

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public TriggerType getTriggerType() { return triggerType; }

    @Getter @Setter private String routeTemplate;
    @Getter @Setter private String entryClassName;
    @Getter @Setter private String entryMethodName;
    @Getter @Setter private long startTime;
    @Getter @Setter private long endTime;
    @Getter @Setter private long totalCostMs;
    @Getter @Setter private int httpStatus;
    @Getter @Setter private String errorType;
    @Getter @Setter private String errorMessage;
    @Getter @Setter private List<ExceptionDetail> exceptionDetails;
    @Getter @Setter private boolean exceptionTruncated;
    @Getter private int droppedEventCount;
    @Getter @Setter private String scenario;
    @Getter @Setter private String inputLabel;
    @Getter @Setter private String environmentLabel;

    public void setDroppedEventCount(int droppedEventCount) { this.droppedEventCount = Math.max(0, droppedEventCount); }
}
