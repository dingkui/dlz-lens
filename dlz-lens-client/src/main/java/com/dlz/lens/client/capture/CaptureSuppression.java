package com.dlz.lens.client.capture;

import java.util.concurrent.Callable;

/**
 * 采集抑制工具：防止 DLZ-Lens 自身基础设施的 IO（如上报 HTTP、spool 文件写入）进入用户故事。
 *
 * <p>基于 ThreadLocal 的嵌套深度计数实现：{@link #call} / {@link #run} 进入时深度 +1，
 * 退出时恢复之前深度（为 0 时移除 ThreadLocal 避免泄漏）。{@link CaptureContexts} 与各适配器通过
 * {@code CaptureContexts.isSuppressed()} 读取该状态并跳过采集。</p>
 *
 * <p>用法：{@code CaptureSuppression.run(() -> transport.send(...))}。</p>
 */
public final class CaptureSuppression {
    /** 当前线程的抑制嵌套深度（null 表示未抑制） */
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();
    /** 工具类，禁止实例化 */
    private CaptureSuppression() {}

    /** 当前线程是否处于采集抑制状态（深度大于 0） */
    public static boolean isSuppressed() {
        Integer depth = DEPTH.get();
        return depth != null && depth > 0;
    }

    /**
     * 在采集抑制状态下执行有返回值的动作，支持嵌套。
     *
     * @param action 待执行动作
     * @param <T>    返回值类型
     * @return 动作返回值
     * @throws Exception 动作抛出的异常原样传播
     */
    public static <T> T call(Callable<T> action) throws Exception {
        Integer previous = DEPTH.get();
        DEPTH.set(previous == null ? 1 : previous + 1);
        try { return action.call(); }
        finally { if (previous == null) DEPTH.remove(); else DEPTH.set(previous); }
    }

    /**
     * 在采集抑制状态下执行无返回值动作，支持嵌套。
     *
     * @param action 待执行动作
     * @throws Exception 动作抛出的异常原样传播
     */
    public static void run(CheckedRunnable action) throws Exception {
        call(() -> { action.run(); return null; });
    }

    /** 允许抛出受检异常的 Runnable */
    public interface CheckedRunnable { void run() throws Exception; }
}