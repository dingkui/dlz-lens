package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.model.TriggerType;
import java.util.*;

/** One row per app, including registered or offline apps with no executions in the selected window. */
final class ApplicationOverview {
    record Problem(String storyInstanceId, String kind, long startTime, String method,
                   String route, String triggerType, List<String> facts, String location) {}
    record Row(String appName, long lastSeenAt, int executionCount, int requestCount, int errorCount,
               int businessFailureCount, int slowCount, int interfaceCount, Problem latestIssue) {}

    private final String name;
    private final String keyword;
    private final Set<String> interfaces = new HashSet<>();
    private boolean matches;
    private int executions, requests, errors, failures, slow;
    private long last;
    private Problem latest;

    ApplicationOverview(String name, String keyword) {
        this.name = name;
        this.keyword = keyword;
        search(name);
    }

    void search(String value) {
        if (!matches && value != null) matches = value.toLowerCase(Locale.ROOT).contains(keyword);
    }

    // Do not group raw URLs containing IDs or query strings into synthetic business entries.
    static boolean hasInterface(RequestTrace trace) {
        return trace.getTriggerType() == TriggerType.HTTP
                && trace.getRouteTemplate() != null && !trace.getRouteTemplate().isBlank();
    }

    void accept(RequestTrace trace, Workbench workbench, Long from, Long to) {
        long time = trace.getStartTime();
        last = Math.max(last, time);
        search(trace.getInstanceId());
        if (!matches) search(ExecutionView.text(trace.getRequestMethod()) + " " + BusinessCatalog.route(trace));
        if (from != null && time < from || to != null && time > to) return;
        executions++;
        var view = workbench.view(trace);
        if (trace.getTriggerType() == TriggerType.HTTP) {
            requests++;
            if (hasInterface(trace)) interfaces.add(view.entry);
        }
        switch (view.kind) {
            case "ERROR" -> errors++;
            case "BUSINESS_FAILURE" -> failures++;
            case "SLOW" -> slow++;
            default -> { return; }
        }
        // Workbench.retained() has the same deterministic newest-first order as /issues.
        if (latest == null) {
            latest = new Problem(trace.getStoryInstanceId(), view.kind, time, trace.getRequestMethod(),
                    BusinessCatalog.route(trace), trace.getTriggerType().name(),
                    view.facts.stream().limit("BUSINESS_FAILURE".equals(view.kind)?3:2).toList(), view.location);
        }
    }

    boolean matches() { return matches; }
    Row row() {
        return new Row(name,last,executions,requests,errors,failures,slow,interfaces.size(),latest);
    }
}
