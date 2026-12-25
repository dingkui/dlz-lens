package com.dlz.lens.client.context;

import com.dlz.lens.client.capture.CaptureSuppression;
import com.dlz.lens.client.capture.SourcePathResolver;
import com.dlz.lens.client.capture.SqlContext;
import com.dlz.lens.protocol.plugin.ContextAccess;
import com.dlz.lens.protocol.plugin.ContextScope;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import com.dlz.lens.protocol.plugin.TraceContext;

/**
 * 协议层 {@link ContextAccess} 的 Client 实现：把抽象的上下文访问契约委托给具体实现。
 *
 * <p>映射关系：</p>
 * <ul>
 *   <li>current/capture/replay/activate：{@link RuntimeTraceContext}；</li>
 *   <li>suppressed：{@link CaptureSuppression}；</li>
 *   <li>logTraceId：{@link LensLogContext}；</li>
 *   <li>resolveSource：{@link SourcePathResolver}；</li>
 *   <li>semantic*：{@link SqlContext}（嵌套语义栈）。</li>
 * </ul>
 *
 * <p>激活语义：{@code activate} 先记录当前上下文作为 previous，再重放快照，返回的
 * {@code ContextScope} 在关闭时恢复 previous 并调用 {@code snapshot.complete()} 释放异步分支计数；
 * 用 AtomicBoolean 保证 close 幂等。</p>
 */
public final class ClientContextAccess implements ContextAccess {
    /** 当前线程的追踪上下文 */
    public TraceContext current() {
        return RuntimeTraceContext.get();
    }

    /** 捕获当前上下文快照（无上下文返回 null） */
    public ContextSnapshot capture() {
        return RuntimeTraceContext.capture();
    }

    /** 将快照重放到当前线程（不保存旧上下文） */
    public void replay(ContextSnapshot snapshot) {
        RuntimeTraceContext.replay((RuntimeTraceContext.TraceSnapshot) snapshot);
    }

    /**
     * 激活上下文快照：重放快照并在关闭时恢复之前的上下文，同时释放快照的异步计数。
     */
    public ContextScope activate(ContextSnapshot snapshot) {
        RuntimeTraceContext previous = RuntimeTraceContext.get();
        replay(snapshot);
        java.util.concurrent.atomic.AtomicBoolean closed =
                new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                if (previous == null) RuntimeTraceContext.unbind();
                else RuntimeTraceContext.bind(previous);
                snapshot.complete();
            }
        };
    }

    /** 是否处于采集抑制状态 */
    public boolean suppressed() {
        return CaptureSuppression.isSuppressed();
    }

    /** 用于日志关联的 traceId */
    public String logTraceId() {
        return LensLogContext.currentTraceId();
    }

    /** 解析源码文件路径 */
    public String resolveSource(String type, String file) {
        return SourcePathResolver.resolve(type, file);
    }

    /** 压入语义作用域 */
    public void semanticPush() {
        SqlContext.push();
    }

    /** 弹出语义作用域 */
    public void semanticPop() {
        SqlContext.pop();
    }

    /** 清空语义上下文 */
    public void semanticClear() {
        SqlContext.clear();
    }

    /** 设置语义键值 */
    public void semanticSet(String key, Object value) {
        SqlContext.set(key, value);
    }

    /** 读取语义值 */
    public Object semanticGet(String key) {
        return SqlContext.get(key);
    }

    /** 移除并返回语义值 */
    public Object semanticRemove(String key) {
        return SqlContext.remove(key);
    }
}