package com.dlz.lens.starter.integration;

import lombok.extern.slf4j.Slf4j;

import org.springframework.core.env.Environment;
import java.util.*;

/**
 * 采集集成状态注册表（每个应用上下文一份）：实现协议层 {@link com.dlz.lens.protocol.plugin.PluginStatusReporter}，记录各适配器的真实状态。
 *
 * <p>状态机：启动时探测为 AVAILABLE 的能力先标记 NO_INSTANCE（可用 ≠ 已安装）；适配器实际安装后转 ENABLED；失败转 DEGRADED 并只告警一次；redis 组降级级联到其已启用的子能力。提供 {@code snapshot()} 供传输层随批次上报状态；SmartInitializingSingleton 阶段对仍为 NO_INSTANCE 且被显式请求的能力发出告警。</p>
 */
@Slf4j
public final class CaptureIntegrationRegistry implements org.springframework.beans.factory.SmartInitializingSingleton, com.dlz.lens.protocol.plugin.PluginStatusReporter {
    private final Map<String, String> states = new LinkedHashMap<>();
    private final Set<String> warned = new HashSet<>();
    private final Environment environment;
    public CaptureIntegrationRegistry(Environment environment, ClassLoader loader) {
        this.environment = environment;
        for (String key : CaptureConditions.DESCRIPTORS.keySet()) {
            String state = CaptureConditions.probe(environment, loader, key).getState().name();
            states.put(key, "AVAILABLE".equals(state) ? "NO_INSTANCE" : state);
            if (!"AVAILABLE".equals(state) && !"DISABLED".equals(state)) warn(key, state);
        }
    }
    public synchronized void installed(String key) {
        if ("NO_INSTANCE".equals(states.get(key))) states.put(key, "ENABLED");
    }
    public synchronized void degraded(String key) {
        if ("redis".equals(key)) {
            new ArrayList<>(states.keySet()).stream().filter(k -> k.startsWith("redis.") && "ENABLED".equals(states.get(k)))
                .forEach(this::degraded);
            return;
        }
        states.put(key, "DEGRADED");
        if (warned.add(key)) log.warn("[dlz-lens] {} capture degraded; application execution is preserved", key);
    }
    private void warn(String key, String state) {
        if ("true".equals(CaptureConditions.mode(environment, key)) && warned.add(key))
            log.warn("[dlz-lens] requested adapter {} unavailable: {}; skipped", key, state);
    }
    public synchronized Map<String, String> snapshot() { return new LinkedHashMap<>(states); }
    @Override public synchronized void afterSingletonsInstantiated() {
        states.forEach((key, state) -> { if ("NO_INSTANCE".equals(state)) warn(key, state); });
    }
}
