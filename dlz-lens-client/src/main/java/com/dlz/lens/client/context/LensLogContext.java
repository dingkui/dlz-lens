package com.dlz.lens.client.context;

import org.slf4j.MDC;

/** Lightweight log correlation context used when the full story collector is absent. */
public final class LensLogContext {
    public static final String TRACE_ID = "traceId";

    private LensLogContext() {}

    public static void put(String traceId) {
        if (traceId == null) MDC.remove(TRACE_ID);
        else MDC.put(TRACE_ID, traceId);
    }

    public static String currentTraceId() {
        String value = MDC.get(TRACE_ID);
        return value == null ? RuntimeTraceContext.currentTraceId() : value;
    }

    public static void clear() {
        MDC.remove(TRACE_ID);
    }
}
