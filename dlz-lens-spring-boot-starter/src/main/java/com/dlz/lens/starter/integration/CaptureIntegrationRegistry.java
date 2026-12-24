package com.dlz.lens.starter.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import java.util.*;

/** Per-application-context state. AVAILABLE never claims an adapter has actually installed. */
public final class CaptureIntegrationRegistry implements org.springframework.beans.factory.SmartInitializingSingleton, com.dlz.lens.protocol.plugin.PluginStatusReporter {
    private static final Logger LOG = LoggerFactory.getLogger(CaptureIntegrationRegistry.class);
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
        if (warned.add(key)) LOG.warn("[dlz-lens] {} capture degraded; application execution is preserved", key);
    }
    private void warn(String key, String state) {
        if ("true".equals(CaptureConditions.mode(environment, key)) && warned.add(key))
            LOG.warn("[dlz-lens] requested adapter {} unavailable: {}; skipped", key, state);
    }
    public synchronized Map<String, String> snapshot() { return new LinkedHashMap<>(states); }
    @Override public synchronized void afterSingletonsInstantiated() {
        states.forEach((key, state) -> { if ("NO_INSTANCE".equals(state)) warn(key, state); });
    }
}
