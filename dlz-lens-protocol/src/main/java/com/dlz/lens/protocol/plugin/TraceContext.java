package com.dlz.lens.protocol.plugin;

import java.util.concurrent.atomic.AtomicInteger;

public interface TraceContext {
    int nextSeq();

    String advanceCausalChain(String eventId);

    long totalCostMs();

    TraceContext startTransaction(String txId);

    void endTransaction();

    String getTraceId();

    void setTraceId(String traceId);

    String getStoryInstanceId();

    void setStoryInstanceId(String storyInstanceId);

    String getSegmentId();

    void setSegmentId(String segmentId);

    String getLaneId();

    void setLaneId(String laneId);

    String getRequestUrl();

    void setRequestUrl(String requestUrl);

    String getRequestMethod();

    void setRequestMethod(String requestMethod);

    String getRouteTemplate();

    void setRouteTemplate(String routeTemplate);

    String getEntryClassName();

    void setEntryClassName(String entryClassName);

    String getEntryMethodName();

    void setEntryMethodName(String entryMethodName);

    String getTransactionId();

    void setTransactionId(String transactionId);

    AtomicInteger getSeq();

    int getActiveAsyncCount();

    long getStartTime();

    void setStartTime(long startTime);

    long getStartNanos();

    void setStartNanos(long startNanos);

    String getConnectionId();

    void setConnectionId(String connectionId);
}
