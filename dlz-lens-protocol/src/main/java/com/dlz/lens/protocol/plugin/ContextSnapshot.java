package com.dlz.lens.protocol.plugin;

public interface ContextSnapshot {
    String getTraceId();

    String getStoryInstanceId();

    String getSegmentId();

    String getLaneId();

    String getRequestUrl();

    String getRequestMethod();

    int getSeq();

    long getStartTime();

    long getStartNanos();

    void complete();
}
