package com.dlz.lens.client.context;

import org.slf4j.MDC;

/**
 * 轻量日志关联上下文：在完整故事采集器不可用时（如仅需要日志 traceId 关联的场景）
 * 通过 SLF4J MDC 的 {@code traceId} 键保存关联标识。
 *
 * <p>读取时优先取 MDC 中的值，缺失时回退到 {@link RuntimeTraceContext#currentTraceId()}，
 * 保证日志关联与请求上下文一致。</p>
 */
public final class LensLogContext {
    /** MDC 中 traceId 的键名 */
    public static final String TRACE_ID = "traceId";

    /** 工具类，禁止实例化 */
    private LensLogContext() {}

    /**
     * 设置 MDC 中的 traceId；为 null 时移除该键。
     */
    public static void put(String traceId) {
        if (traceId == null) MDC.remove(TRACE_ID);
        else MDC.put(TRACE_ID, traceId);
    }

    /**
     * 读取当前用于日志关联的 traceId：优先 MDC，其次运行时追踪上下文。
     */
    public static String currentTraceId() {
        String value = MDC.get(TRACE_ID);
        return value == null ? RuntimeTraceContext.currentTraceId() : value;
    }

    /** 清理 MDC 中的 traceId */
    public static void clear() {
        MDC.remove(TRACE_ID);
    }
}