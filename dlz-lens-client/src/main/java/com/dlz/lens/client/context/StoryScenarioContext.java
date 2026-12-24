package com.dlz.lens.client.context;

import com.dlz.lens.protocol.transport.TraceCompletion;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Test labels survive asynchronous story finalization without collecting request values. */
public final class StoryScenarioContext {
    private static final int MAX_ENTRIES = 10000;
    private static final long TTL_MS = 10 * 60 * 1000L;
    private static final Map<String, Labels> LABELS = new LinkedHashMap<>();

    private StoryScenarioContext() {}

    public static void tagCurrent(String scenario, String inputLabel, String environment) {
        RuntimeTraceContext current = RuntimeTraceContext.get();
        if (current == null) throw new IllegalStateException("No active Lens request context");
        tag(current.getStoryInstanceId(), scenario, inputLabel, environment);
    }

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

    static synchronized Labels consume(String storyInstanceId) {
        Labels labels = LABELS.remove(storyInstanceId);
        return labels != null && System.currentTimeMillis() - labels.createdAt <= TTL_MS
                ? labels
                : null;
    }

    static synchronized void finalized(String storyInstanceId) {
        LABELS.remove(storyInstanceId);
    }

    /**
     * Moves agent labels into the sanitized completion envelope; the sender registry is cleared.
     */
    public static void writeCompletion(TraceCompletion completion) {
        Labels labels = consume(completion.getStoryInstanceId());
        if (labels == null) return;
        completion.setScenario(labels.scenario);
        completion.setInputLabel(labels.inputLabel);
        completion.setEnvironmentLabel(labels.environment);
    }

    /** Reattaches transported labels before the server compiles the completed instance. */
    static String label(String value) {
        if (value == null || value.trim().isEmpty()) return "";
        String trimmed = value.trim();
        if (!trimmed.matches("[A-Za-z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException(
                    "Labels must be identifiers of 1-64 letters, digits, _, ., :, or -");
        return trimmed;
    }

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
