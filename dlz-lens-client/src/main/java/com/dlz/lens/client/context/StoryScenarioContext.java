package com.dlz.lens.client.context;

import com.dlz.lens.protocol.transport.TraceCompletion;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 故事场景标签上下文：保存测试/回放等场景标签（scenario、inputLabel、environment），
 * 使其在异步故事最终完成时仍能附加到完成事实上，同时不采集请求值本身。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>进程内按 storyInstanceId 保存标签（LinkedHashMap，synchronized 保护）；</li>
 *   <li>容量上限 10000，TTL 10 分钟；写入前清理过期项，超限时淘汰最旧条目；</li>
 *   <li>标签值必须是 1~64 位字母数字或 {@code _ . : -} 的标识符，非法值抛 IllegalArgumentException；</li>
 *   <li>完成时通过 {@link #writeCompletion} 消费（取出即删除）并把标签写入 {@link TraceCompletion} 的
 *       scenario/inputLabel/environmentLabel 字段，另提供 {@code finalized} 直接清理。</li>
 * </ul>
 */
public final class StoryScenarioContext {
    /** 最大保存条目数 */
    private static final int MAX_ENTRIES = 10000;
    /** 条目存活时间（10 分钟） */
    private static final long TTL_MS = 10 * 60 * 1000L;
    /** 故事实例 ID -> 场景标签 */
    private static final Map<String, Labels> LABELS = new LinkedHashMap<>();

    /** 工具类，禁止实例化 */
    private StoryScenarioContext() {}

    /**
     * 为当前线程活动请求的故事打标签。
     *
     * @param scenario     场景标识
     * @param inputLabel   输入标签
     * @param environment  环境标签
     * @throws IllegalStateException 当前线程无活动 Lens 请求上下文时抛出
     */
    public static void tagCurrent(String scenario, String inputLabel, String environment) {
        RuntimeTraceContext current = RuntimeTraceContext.get();
        if (current == null) throw new IllegalStateException("No active Lens request context");
        tag(current.getStoryInstanceId(), scenario, inputLabel, environment);
    }

    /**
     * 为指定故事实例打标签：先清理过期项；容量满且为新故事时淘汰最旧条目；标签值经过标识符校验。
     *
     * @param storyInstanceId 故事实例 ID（必需）
     * @param scenario        场景标识
     * @param inputLabel      输入标签
     * @param environment     环境标签
     * @throws IllegalArgumentException 故事 ID 为空或标签格式非法时抛出
     */
    public static synchronized void tag(
            String storyInstanceId, String scenario, String inputLabel, String environment) {
        if (storyInstanceId == null || storyInstanceId.trim().isEmpty())
            throw new IllegalArgumentException("storyInstanceId is required");
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Labels>> iterator = LABELS.entrySet().iterator();
        while (iterator.hasNext())
            if (now - iterator.next().getValue().createdAt > TTL_MS) iterator.remove();
        if (LABELS.size() >= MAX_ENTRIES && !LABELS.containsKey(storyInstanceId))
            LABELS.remove(LABELS.keySet().iterator().next());
        LABELS.put(
                storyInstanceId,
                new Labels(label(scenario), label(inputLabel), label(environment), now));
    }

    /** 取出并删除指定故事的标签；不存在或已过期时返回 null */
    static synchronized Labels consume(String storyInstanceId) {
        Labels labels = LABELS.remove(storyInstanceId);
        return labels != null && System.currentTimeMillis() - labels.createdAt <= TTL_MS
                ? labels
                : null;
    }

    /** 标记故事已完成，清理标签 */
    static synchronized void finalized(String storyInstanceId) {
        LABELS.remove(storyInstanceId);
    }

    /**
     * 把 Agent 侧标签移入脱敏后的完成事实信封；消费后发送方注册表条目被清除。
     */
    public static void writeCompletion(TraceCompletion completion) {
        Labels labels = consume(completion.getStoryInstanceId());
        if (labels == null) return;
        completion.setScenario(labels.scenario);
        completion.setInputLabel(labels.inputLabel);
        completion.setEnvironmentLabel(labels.environment);
    }

    /** 校验并规范化标签值：null/空白返回空串；非标识符格式抛异常 */
    static String label(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String trimmed = value.trim();
        if (!trimmed.matches("[A-Za-z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException(
                    "Labels must be identifiers of 1-64 letters, digits, _, ., :, or -");
        return trimmed;
    }

    /** 不可变标签数据 */
    static final class Labels {
        final String scenario;
        final String inputLabel;
        final String environment;
        final long createdAt;

        Labels(String scenario, String inputLabel, String environment, long createdAt) {
            this.scenario = scenario;
            this.inputLabel = inputLabel;
            this.environment = environment;
            this.createdAt = createdAt;
        }
    }
}