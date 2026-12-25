package com.dlz.lens.protocol.plugin;

import lombok.Getter;
import java.util.Objects;

/**
 * 能力探测结果：描述某项能力（如某个框架适配器）的前置条件是否满足。
 *
 * <p>注意：{@link State#AVAILABLE} 只表示前置条件满足（依赖存在、版本兼容且未被禁用），
 * 并不代表适配器已经实际安装；是否安装需结合 {@link PluginStatusReporter} 的状态。</p>
 *
 * <p>用法：适配器在探测阶段返回本对象，运行时据此决定是否继续安装。</p>
 */
public final class CapabilityResult {
    /** 能力状态枚举 */
    public enum State {
        /** 前置条件满足，可以安装 */
        AVAILABLE,
        /** 功能被配置显式禁用 */
        DISABLED,
        /** 缺少必需依赖（如目标框架类不存在） */
        MISSING_DEPENDENCY,
        /** 依赖存在但版本不兼容 */
        INCOMPATIBLE
    }

    /** 状态 */
    @Getter private final State state;
    /** 原因说明（用于诊断，可为 null） */
    @Getter private final String reason;

    /**
     * 构造探测结果。
     *
     * @param state  状态（不可为 null）
     * @param reason 原因说明
     * @throws NullPointerException state 为 null 时抛出
     */
    public CapabilityResult(State state, String reason) {
        this.state = Objects.requireNonNull(state);
        this.reason = reason;
    }

    /** 是否可用（状态为 AVAILABLE） */
    public boolean isAvailable() {
        return state == State.AVAILABLE;
    }
}