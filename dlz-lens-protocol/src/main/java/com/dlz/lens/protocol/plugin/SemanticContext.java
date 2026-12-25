package com.dlz.lens.protocol.plugin;

/**
 * 语义上下文：与追踪上下文分离的“业务语义”键值存储入口（线程内栈式作用域）。
 *
 * <p>用于在业务/框架代码中临时放置语义信息（例如当前执行到的 Mapper 位置），
 * 供采集适配器在事件产生时读取，从而把 IO 事件关联到业务语义。</p>
 *
 * <p>典型用法（推荐使用 try-with-resources 保证配对）：</p>
 * <pre>{@code
 * try (SemanticContext.Scope ignored = SemanticContext.push()) {
 *     SemanticContext.set("key", value);
 *     // ... 业务执行 ...
 * }
 * }</pre>
 * <p>当运行时未注册 {@link ContextAccess}（未启用采集）时，所有方法均为无操作，
 * 不会产生额外开销。取值、移除方法返回泛型对象，调用方需自行保证类型正确。</p>
 */
public final class SemanticContext {
    /** 工具类，禁止实例化 */
    private SemanticContext() {}

    /**
     * 压入一层语义作用域，返回可自动关闭的作用域句柄。
     *
     * @return AutoCloseable 作用域，close() 时自动弹出并恢复上一层
     */
    public static Scope push() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticPush();
        return new Scope();
    }

    /** 弹出当前语义作用域；与 push() 成对使用 */
    public static void pop() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticPop();
    }

    /** 清空当前线程的语义上下文 */
    public static void clear() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticClear();
    }

    /**
     * 在当前语义作用域中设置键值。
     *
     * @param key   键
     * @param value 值（可为任意对象）
     */
    public static void set(String key, Object value) {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticSet(key, value);
    }

    /**
     * 读取当前语义作用域中的值。
     *
     * @param key 键
     * @param <T> 期望的值类型（由调用方保证正确）
     * @return 对应的值，不存在或采集未启用时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T get(String key) {
        return CaptureContexts.access() == null
                ? null
                : (T) CaptureContexts.access().semanticGet(key);
    }

    /**
     * 移除并返回当前语义作用域中的值。
     *
     * @param key 键
     * @param <T> 期望的值类型
     * @return 被移除的值，不存在时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T remove(String key) {
        return CaptureContexts.access() == null
                ? null
                : (T) CaptureContexts.access().semanticRemove(key);
    }

    /** 设置当前 Mapper 位置语义（等价于 set("mapperLocation", value)） */
    public static void setMapperLocation(Object value) {
        set("mapperLocation", value);
    }

    /** 读取当前 Mapper 位置语义（等价于 get("mapperLocation")） */
    public static Object getMapperLocation() {
        return get("mapperLocation");
    }

    /**
     * 语义作用域句柄，实现 {@link AutoCloseable}，支持 try-with-resources 自动弹出。
     * 多次 close 只会生效一次（幂等）。
     */
    public static final class Scope implements AutoCloseable {
        /** 是否已关闭，防止重复 pop */
        private boolean closed;

        /** 关闭作用域，仅首次调用生效 */
        public void close() {
            if (!closed) {
                closed = true;
                pop();
            }
        }
    }
}