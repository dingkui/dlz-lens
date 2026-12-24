package com.dlz.lens.protocol.plugin;

public interface ContextAccess {
    TraceContext current();

    ContextSnapshot capture();

    void replay(ContextSnapshot snapshot);

    ContextScope activate(ContextSnapshot snapshot);

    boolean suppressed();

    String logTraceId();

    String resolveSource(String className, String fileName);

    void semanticPush();

    void semanticPop();

    void semanticClear();

    void semanticSet(String key, Object value);

    Object semanticGet(String key);

    Object semanticRemove(String key);
}
