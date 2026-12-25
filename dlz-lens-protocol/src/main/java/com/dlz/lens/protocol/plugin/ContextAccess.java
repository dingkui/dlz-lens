package com.dlz.lens.protocol.plugin;

/**
 * 上下文访问接口：运行时对插件暴露的上下文操作 SPI。
 *
 * <p>为保持协议模块与框架无关，本模块只定义接口，具体线程上下文实现由运行时（Starter）提供。
 * 通过 {@link CaptureContexts#install(ContextAccess)} 注册后，插件即可读取当前追踪上下文、
 * 捕获/恢复快照、进行语义上下文操作以及解析源码路径。</p>
 */
public interface ContextAccess {
    /** 获取当前线程的追踪上下文，不存在时返回 null */
    TraceContext current();

    /** 捕获当前线程上下文快照，供跨线程传递 */
    ContextSnapshot capture();

    /** 将快照内容“重放”到当前上下文（不创建新作用域，不改变激活栈） */
    void replay(ContextSnapshot snapshot);

    /**
     * 激活一个上下文快照，返回可在关闭时恢复原上下文的作用域句柄。
     *
     * @param snapshot 待激活的快照
     * @return 作用域句柄，close() 时恢复之前的上下文
     */
    ContextScope activate(ContextSnapshot snapshot);

    /** 当前是否处于抑制采集状态（例如内部链路避免自采集） */
    boolean suppressed();

    /** 获取用于日志关联的 Trace ID 字符串 */
    String logTraceId();

    /**
     * 根据类名/文件名解析源码位置（如相对路径）。
     *
     * @param className 类名
     * @param fileName  文件名
     * @return 解析出的源码标识，无法解析时返回 null
     */
    String resolveSource(String className, String fileName);

    /** 压入一层语义上下文作用域 */
    void semanticPush();

    /** 弹出当前语义上下文作用域 */
    void semanticPop();

    /** 清空当前线程的语义上下文 */
    void semanticClear();

    /** 在当前语义上下文设置键值 */
    void semanticSet(String key, Object value);

    /** 读取当前语义上下文中的值 */
    Object semanticGet(String key);

    /** 移除并返回当前语义上下文中的值 */
    Object semanticRemove(String key);
}