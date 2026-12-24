package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Runtime capture policy. Sampling is stable for every event in a request story. */
final class CaptureControl {
    private volatile Policy current;
    private final double configuredRate;
    private final String configuredStrategy;
    private final AtomicLong overheadNanos = new AtomicLong();
    private final AtomicLong overheadSamples = new AtomicLong();
    private final Map<String, AtomicLong> reasons = new ConcurrentHashMap<>();

    CaptureControl(CaptureConfig config) {
        configuredRate = config.getSampleRate();
        configuredStrategy = config.getStackStrategy();
        Policy expired = new Policy(false, 0, configuredRate, configuredStrategy, null);
        current = new Policy(config.isCaptureEnabled(), config.getCaptureDurationMs() == 0 ? 0
                : System.currentTimeMillis() + config.getCaptureDurationMs(), configuredRate, configuredStrategy, expired);
        for (String reason : new String[]{"sampledOut", "capturePaused", "queueFull", "overload", "sanitization"})
            reasons.put(reason, new AtomicLong());
    }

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

    boolean isEnabled() { return policy().enabled; }
    String getStackStrategy() { return policy().stackStrategy; }

    boolean sample(String key) {
        double sampleRate = policy().sampleRate;
        if (sampleRate >= 1) return true;
        if (sampleRate <= 0) return false;
        // FNV-1a supplies a repeatable decision for propagated request IDs.
        long hash = 2166136261L;
        for (int i = 0; i < key.length(); i++) hash = ((hash ^ key.charAt(i)) * 16777619L) & 0xffffffffL;
        return hash / 4294967296.0 < sampleRate;
    }

    synchronized void temporary(long durationMs, double rate, String strategy) {
        if (durationMs < 1 || durationMs > 86400000)
            throw new IllegalArgumentException("durationMs must be between 1 and 86400000");
        CaptureConfig validation = new CaptureConfig();
        validation.setSampleRate(rate);
        validation.setStackStrategy(strategy);
        current = new Policy(true, System.currentTimeMillis() + durationMs, rate, validation.getStackStrategy(), policy());
    }

    synchronized void pause() { current = new Policy(false, 0, configuredRate, configuredStrategy, null); }
    synchronized void resume() { current = new Policy(true, 0, configuredRate, configuredStrategy, null); }
    void dropped(String reason) { reasons.computeIfAbsent(reason,key->new AtomicLong()).incrementAndGet(); }
    void measured(long nanos) { overheadNanos.addAndGet(Math.max(0, nanos)); overheadSamples.incrementAndGet(); }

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
