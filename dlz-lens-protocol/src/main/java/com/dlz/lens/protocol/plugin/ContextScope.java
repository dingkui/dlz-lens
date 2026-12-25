package com.dlz.lens.protocol.plugin;

/**
 * 上下文作用域句柄：在 close() 时恢复激活前的上一个线程上下文。
 *
 * <p>必须与 {@link ContextAccess#activate(ContextSnapshot)} 在同一线程上配对使用，
 * 通常配合 try-with-resources 保证正确恢复。若激活未成功或需占位，可使用 {@link #NOOP}。</p>
 */
public interface ContextScope extends AutoCloseable {
    /** 空作用域：close() 不做任何事 */
    ContextScope NOOP = () -> {};

    /** 关闭作用域并恢复上一层上下文 */
    @Override
    void close();
}