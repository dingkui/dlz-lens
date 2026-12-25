package com.dlz.lens.admin.workspace;

import com.dlz.lens.protocol.transport.EventBatch;
import java.util.*;

/**
 * 客户端安装状态存储：有界、临时的 Agent 安装/心跳报告（按应用/实例/启动标识）。
 *
 * <p>设计要点：过期报告不会被当作“当前安装”证据；快照返回带原因的状态说明。</p>
 */
public final class ClientStatusStore {
    private final Map<List<String>, Map<String, Object>> clients = new LinkedHashMap<>();
    private final java.util.function.LongSupplier clock;
    public ClientStatusStore() { this(System::currentTimeMillis); }
    ClientStatusStore(java.util.function.LongSupplier clock) { this.clock = clock; }
    private static final Map<String, String> LABELS = Map.of(
        "ENABLED", "已安装", "DISABLED", "已关闭", "MISSING_DEPENDENCY", "缺少依赖",
        "INCOMPATIBLE", "能力不兼容", "NO_INSTANCE", "未发现实例", "DEGRADED", "已降级");
    public synchronized void accept(EventBatch batch) {
        if (batch.getIntegrations().isEmpty()) return;
        for (String id : Arrays.asList(batch.getAppName(), batch.getInstanceId(), batch.getBootId()))
            if (id == null || id.length() > 200) throw new IllegalArgumentException("Invalid client identity");
        if (batch.getIntegrations().size() > 30) throw new IllegalArgumentException("Too many integrations");
        List<String> key = List.of(batch.getAppName(), batch.getInstanceId(), batch.getBootId());
        Map<String, Object> old = clients.get(key);
        if (old != null && ((Number) old.get("statusObservedAt")).longValue() >= batch.getStatusObservedAt()) return;
        List<Map<String, String>> states = new ArrayList<>();
        batch.getIntegrations().forEach((adapter, state) -> {
            if (adapter == null || !adapter.matches("[a-z.-]{1,60}") || !LABELS.containsKey(state))
                throw new IllegalArgumentException("Invalid integration state");
            states.add(Map.of("adapter", adapter, "state", state, "label", LABELS.get(state), "reason", reason(state)));
        });
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("appName", batch.getAppName()); report.put("instanceId", batch.getInstanceId());
        report.put("bootId", batch.getBootId()); report.put("build", batch.getBuildIdentity());
        report.put("statusObservedAt", batch.getStatusObservedAt()); report.put("receivedAt", clock.getAsLong());
        report.put("integrations", states); clients.remove(key); clients.put(key, report);
        while (clients.size() > 1000) clients.remove(clients.keySet().iterator().next());
    }
    public synchronized List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> result = new ArrayList<>();
        clients.values().forEach(report -> {
            Map<String, Object> copy = new LinkedHashMap<>(report);
            long age = Math.max(0, clock.getAsLong() - ((Number) report.get("receivedAt")).longValue());
            long observedAge = clock.getAsLong() - ((Number) report.get("statusObservedAt")).longValue();
            copy.put("stale", age > 90000 || observedAge > 90000 || observedAge < -300000);
            copy.put("ageMs", age); result.add(copy);
        });
        return result;
    }
    private static String reason(String state) {
        return switch(state) {
            case "ENABLED" -> "业务端已确认适配安装；不代表已执行对应 IO。";
            case "DISABLED" -> "业务端组件开关关闭。";
            case "MISSING_DEPENDENCY" -> "业务端缺少适配所需框架。";
            case "INCOMPATIBLE" -> "业务端必需 API 或运行条件不满足。";
            case "NO_INSTANCE" -> "依赖可用，尚未发现可采集对象。";
            default -> "Lens 安装或采集故障，已保留业务执行。";
        };
    }
}
