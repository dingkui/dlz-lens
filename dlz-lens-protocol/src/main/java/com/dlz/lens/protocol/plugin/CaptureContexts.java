package com.dlz.lens.protocol.plugin;

/**
 * 运行时服务注册与静态访问入口（类似服务定位器）。
 *
 * <p>本类只保存一个全局 {@link ContextAccess} 引用，本身不包含任何 ThreadLocal 或框架相关实现，
 * 保持协议模块与框架无关。运行时通过 {@link #install(ContextAccess)} 注入实现后，
 * 插件端即可使用本类的静态方法读取当前上下文、捕获/恢复快照与解析源码。</p>
 *
 * <p>注意：未安装实现时，所有访问方法都安全返回 null / NOOP / false。</p>
 */
public final class CaptureContexts {
    /** 全局上下文访问实现引用，volatile 保证多线程可见性 */
    private static volatile ContextAccess access;

    /** 工具类，禁止实例化 */
    private CaptureContexts() {}

    /**
     * 安装（替换）运行时的上下文访问实现。
     *
     * @param value 实现对象，可为 null（表示卸载）
     */
    public static void install(ContextAccess value) {
        access = value;
    }

    /** 获取当前线程的追踪上下文；未安装或不存在时返回 null */
    public static TraceContext current() {
        return access == null ? null : access.current();
    }

    /** 捕获当前线程上下文快照；未安装时返回 null */
    public static ContextSnapshot capture() {
        return access == null ? null : access.capture();
    }

    /**
     * 激活上下文快照；未安装或快照为空时返回空作用域 {@link ContextScope#NOOP}。
     *
     * @param value 上下文快照
     * @return 关闭时恢复原上下文的作用域
     */
    public static ContextScope activate(ContextSnapshot value) {
        return access == null || value == null ? ContextScope.NOOP : access.activate(value);
    }

    /** 将快照重放到当前上下文；未安装或快照为空时无操作 */
    public static void replay(ContextSnapshot value) {
        if (access != null && value != null) access.replay(value);
    }

    /** 当前是否处于抑制采集状态；未安装时返回 false */
    public static boolean isSuppressed() {
        return access != null && access.suppressed();
    }

    /** 获取用于日志关联的 Trace ID；未安装时返回 null */
    public static String currentTraceId() {
        return access == null ? null : access.logTraceId();
    }

    /**
     * 解析源码位置；未安装时返回 null。
     *
     * @param type 类名
     * @param file 文件名
     * @return 解析结果
     */
    public static String resolveSource(String type, String file) {
        return access == null ? null : access.resolveSource(type, file);
    }

    /** 包级可见：提供给 {@link SemanticContext} 等协议内部类直接访问底层实现 */
    static ContextAccess access() {
        return access;
    }
}