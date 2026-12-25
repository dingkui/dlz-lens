package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 运行时采集策略控制：维护当前生效的开关、采样率、栈策略与临时窗口，并统计丢弃原因与采集开销。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>策略不可变对象 {@link Policy}，通过替换引用（volatile）实现无锁读取；</li>
 *   <li>临时采集使用带过期时间（untilEpochMs）的策略链：到期时沿 previous 回溯找到未过期的策略，
 *       从而支持“临时窗口结束后自动恢复之前策略”；</li>
 *   <li>采样以请求 ID 为 key 做 FNV-1a 哈希后与采样率比较，保证同一请求内所有事件决策一致且跨进程可复现；</li>
 *   <li>按原因（sampledOut/capturePaused/queueFull/overload/sanitization）累计丢弃数，并采样记录
 *       newRecord+collect 的平均耗时供状态诊断。</li>
 * </ul>
 */
final class CaptureControl {
    /** 当前策略 */
    private volatile Policy current;
    /** 配置的默认采样率（暂停/恢复时回退） */
    private final double configuredRate;
    /** 配置的默认栈策略 */
    private final String configuredStrategy;
    /** 累计采集开销（纳秒）与采样次数 */
    private final AtomicLong overheadNanos = new AtomicLong();
    private final AtomicLong overheadSamples = new AtomicLong();
    /** 各原因丢弃计数 */
    private final Map<String, AtomicLong> reasons = new ConcurrentHashMap<>();

    /**
     * 构造策略控制：初始策略来自配置；若 captureDurationMs>0 则设置过期时间，到期后自动回到上一级。
     */
    CaptureControl(CaptureConfig config) {
        configuredRate = config.getSampleRate();
        configuredStrategy = config.getStackStrategy();
        Policy expired = new Policy(false, 0, configuredRate, configuredStrategy, null);
        current = new Policy(config.isCaptureEnabled(), config.getCaptureDurationMs() == 0 ? 0
                : System.currentTimeMillis() + config.getCaptureDurationMs(), configuredRate, configuredStrategy, expired);
        for (String reason : new String[]{"sampledOut", "capturePaused", "queueFull", "overload", "sanitization"})
            reasons.put(reason, new AtomicLong());
    }

    /** 获取当前有效策略，若临时策略已过期则回溯到未过期策略并写回 */
    private Policy policy() {
        Policy value = current;
        if (value.untilEpochMs != 0 && System.currentTimeMillis() >= value.untilEpochMs) {
            synchronized (this) {
                value = current;
                while (value.untilEpochMs != 0 && System.currentTimeMillis() >= value.untilEpochMs)
                    value = value.previous;
                current = value;
            }
        }
        return value;
    }

    /** 当前是否启用采集 */
    boolean isEnabled() { return policy().enabled; }

    /** 当前栈采集策略（FULL/CALLER/ERROR_SLOW/NONE） */
    String getStackStrategy() { return policy().stackStrategy; }

    /**
     * 按采样率决定某 key 是否采集：采样率 >=1 全采，<=0 全不采；
     * 中间值使用 FNV-1a 对 key 做稳定哈希并映射到 [0,1) 比较，保证同一 key 结果可复现。
     *
     * @param key 采样键（故事实例 ID 或事件 ID）
     * @return true 表示采集
     */
    boolean sample(String key) {
        double sampleRate = policy().sampleRate;
        if (sampleRate >= 1) return true;
        if (sampleRate <= 0) return false;
        // FNV-1a supplies a repeatable decision for propagated request IDs.
        long hash = 2166136261L;
        for (int i = 0; i < key.length(); i++) hash = ((hash ^ key.charAt(i)) * 16777619L) & 0xffffffffL;
        return hash / 4294967296.0 < sampleRate;
    }

    /**
     * 开启临时采集窗口：durationMs 必须在 1~86400000（24h）之间，rate 与 strategy 复用
     * {@link CaptureConfig} 的校验规则；新策略以当前策略为 previous 压在栈顶。
     *
     * @param durationMs 窗口时长（毫秒）
     * @param rate       临时采样率
     * @param strategy   临时栈策略
     * @throws IllegalArgumentException 参数非法时抛出
     */
    synchronized void temporary(long durationMs, double rate, String strategy) {
        if (durationMs < 1 || durationMs > 86400000)
            throw new IllegalArgumentException("durationMs must be between 1 and 86400000");
        CaptureConfig validation = new CaptureConfig();
        validation.setSampleRate(rate);
        validation.setStackStrategy(strategy);
        current = new Policy(true, System.currentTimeMillis() + durationMs, rate, validation.getStackStrategy(), policy());
    }

    /** 暂停采集（直到 resume） */
    synchronized void pause() { current = new Policy(false, 0, configuredRate, configuredStrategy, null); }
    /** 恢复采集（回到配置默认策略） */
    synchronized void resume() { current = new Policy(true, 0, configuredRate, configuredStrategy, null); }
    /** 记录一次指定原因的丢弃 */
    void dropped(String reason) { reasons.computeIfAbsent(reason,key->new AtomicLong()).incrementAndGet(); }
    /** 采样记录一次采集开销（纳秒） */
    void measured(long nanos) { overheadNanos.addAndGet(Math.max(0, nanos)); overheadSamples.incrementAndGet(); }

    /**
     * 生成策略与统计快照（用于状态展示/诊断接口）。
     *
     * @param accepted 已接受数
     * @param dropped  已丢弃数
     * @return 有序 Map 快照
     */
    Map<String, Object> snapshot(long accepted, long dropped) {
        Map<String, Object> result = new LinkedHashMap<>();
        Policy policy = policy();
        result.put("enabled", policy.enabled);
        result.put("sampleRate", policy.sampleRate);
        result.put("stackStrategy", policy.stackStrategy);
        result.put("untilEpochMs", policy.untilEpochMs);
        result.put("remainingMs", policy.untilEpochMs == 0 ? 0 : Math.max(0, policy.untilEpochMs - System.currentTimeMillis()));
        result.put("accepted", accepted);
        result.put("dropped", dropped);
        Map<String, Long> counts = new LinkedHashMap<>();
        reasons.forEach((key, value) -> counts.put(key, value.get()));
        result.put("droppedByReason", counts);
        long samples = overheadSamples.get();
        long nanos = overheadNanos.get();
        result.put("overheadSamples", samples);
        result.put("overheadNanos", nanos);
        result.put("averageOverheadMicros", samples == 0 ? 0.0 : nanos / (samples * 1000.0));
        result.put("overheadScope", "collector newRecord and collect calls; excludes business execution and async processing");
        return result;
    }

    /** 不可变策略对象，previous 指向被覆盖的旧策略以支持临时窗口到期恢复 */
    private static final class Policy {
        final boolean enabled;
        final long untilEpochMs;
        final double sampleRate;
        final String stackStrategy;
        final Policy previous;
        Policy(boolean enabled, long untilEpochMs, double sampleRate, String stackStrategy, Policy previous) {
            this.enabled = enabled;
            this.untilEpochMs = untilEpochMs;
            this.sampleRate = sampleRate;
            this.stackStrategy = stackStrategy;
            this.previous = previous;
        }
    }
}