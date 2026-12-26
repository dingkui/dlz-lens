package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.analysis.StoryFinding;
import com.dlz.lens.admin.analysis.StoryObservation;
import com.dlz.lens.admin.analysis.StoryStep;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.StoryCompleteness;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.SourceAnchor;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;

/**
 * 调查对比服务：比较分离的（已保存/现场捕获）、保守脱敏的观测，用于“修改前后”排查。
 *
 * <p>设计要点：</p>
 * <ul>
 * <li>严格校验可比性：方法/路由/应用/标签/场景/环境需显式匹配，同一请求实例不能自比；</li>
 * <li>状态区分 INCOMPLETE（证据不完整）、OBSERVATION_ONLY（仅观测）、NOT_COMPARABLE（不可比）；</li>
 * <li>报告只陈述观测差异与可能原因，永不输出验收 PASS；观测不足以证明修复。</li>
 * </ul>
 */
public class InvestigationService {
    private final AdminEventProcessor collector;
    private final SavedStoryStore savedStories;
    private final ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public InvestigationService(AdminEventProcessor collector, SavedStoryStore savedStories) {
        this.collector = Objects.requireNonNull(collector); this.savedStories = Objects.requireNonNull(savedStories);
    }

    public SavedStory saved(String id) throws IOException {
        SavedStory saved = savedStories.read(id);
        if (saved == null) throw new EvidenceNotFoundException();
        return saved;
    }

    public Map<String, Object> compare(Map<String, String> request) throws IOException {
        if (request == null || hasText(request.get("beforeSavedId")) == hasText(request.get("beforeStoryInstanceId")))
            throw new IllegalArgumentException("Provide exactly one of beforeSavedId or beforeStoryInstanceId");
        boolean savedAfter = hasText(request.get("afterSavedId"));
        boolean liveAfter = hasText(request.get("afterStoryInstanceId"));
        if (savedAfter == liveAfter)
            throw new IllegalArgumentException("Provide exactly one of afterSavedId or afterStoryInstanceId");
        SavedStory before = hasText(request.get("beforeSavedId")) ? saved(request.get("beforeSavedId"))
                : live(request.get("beforeStoryInstanceId"));
        SavedStory after = savedAfter ? saved(request.get("afterSavedId")) : live(request.get("afterStoryInstanceId"));
        return compare(before, after);
    }

/**
 * 比较两份保存/捕获的观测：校验可比性（方法/路由/应用/标签/场景/环境，禁止同一实例），编译双方故事并给出观测差异与差异说明；不输出验收 PASS。
 */
    public Map<String, Object> compare(SavedStory before, SavedStory after) {
        RequestTrace left = before.getInstance(), right = after.getInstance();
        StoryObservation a = compile(before), b = compile(after);
        List<String> notes = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        String leftMethod = method(left), rightMethod = method(right);
        String leftRoute = InvestigationPrivacy.route(left), rightRoute = InvestigationPrivacy.route(right);
        if (!known(leftMethod) || !known(rightMethod)) mismatches.add("请求方法未确认，无法确定是否来自同一接口。");
        else explicitMatch("请求方法", leftMethod, rightMethod, mismatches, notes);
        if (!known(leftRoute) || !known(rightRoute)) mismatches.add("接口路线未确认，无法确定是否来自同一接口。");
        else explicitMatch("接口路线", leftRoute, rightRoute, mismatches, notes);
        explicitMatch("应用", application(before), application(after), mismatches, notes);
        explicitMatch("输入标签", left.getInputLabel(), right.getInputLabel(), mismatches, notes);
        explicitMatch("场景", left.getScenario(), right.getScenario(), mismatches, notes);
        explicitMatch("环境", environment(before), environment(after), mismatches, notes);
        if (Objects.equals(left.getStoryInstanceId(), right.getStoryInstanceId()))
            mismatches.add("两份证据来自同一个请求实例，并非独立的修改前后执行。请重新执行接口并选择新的请求。");

        boolean complete = complete(left) && complete(right);
        String status = !complete ? "INCOMPLETE" : mismatches.isEmpty() ? "OBSERVATION_ONLY" : "NOT_COMPARABLE";
        if (!complete) notes.add("至少一份请求尚未最终归档，或存在丢弃、超时和不完整证据；变化不能作为修复结论。");
        notes.addAll(mismatches);
        notes.add("每侧只有一次观察；耗时变化不等于性能验证成功。应保持相同输入和环境，重复执行后做正式验收。");
        notes.add("线索未再次出现只表示这次没有观察到；业务结果与断言尚未验证。");

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", status); response.put("canCompare", complete && mismatches.isEmpty());
        response.put("notes", notes); response.put("before", summary(before)); response.put("after", summary(after));
        List<Map<String, Object>> metrics = new ArrayList<>();
        metric(metrics, "totalCostMs", "请求耗时（ms）", left.getTotalCostMs(), right.getTotalCostMs());
        metric(metrics, "eventCount", "已观察事件数", count(a, "EVENT.count"), count(b, "EVENT.count"));
        metric(metrics, "sqlCount", "SQL 次数", count(a, "SQL.count"), count(b, "SQL.count"));
        metric(metrics, "httpCount", "外部 HTTP 次数", count(a, "HTTP.count"), count(b, "HTTP.count"));
        metric(metrics, "redisCount", "Redis 次数", count(a, "REDIS.count"), count(b, "REDIS.count"));
        metric(metrics, "transactionCount", "事务事件数", count(a, "TX.count"), count(b, "TX.count"));
        metric(metrics, "errorCount", "失败操作数", left.getErrorCount(), right.getErrorCount());
        metric(metrics, "droppedEventCount", "已知丢弃事件数", left.getDroppedEventCount(), right.getDroppedEventCount());
        response.put("metrics", metrics);
        Set<String> leftKinds = kinds(a), rightKinds = kinds(b);
        Map<String, Object> findings = new LinkedHashMap<>();
        findings.put("added", difference(rightKinds, leftKinds)); findings.put("resolved", difference(leftKinds, rightKinds));
        List<String> remaining = new ArrayList<>(leftKinds); remaining.retainAll(rightKinds);
        findings.put("remaining", remaining); response.put("findings", findings);
        response.put("firstDivergence", divergence(a, b));
        return response;
    }

    /** Export policy creates a detached snapshot without retaining a new saved item. */
    public SavedStory live(String id) throws IOException {
        if (id.length() > 256) throw new IllegalArgumentException("Invalid request instance id");
        RequestTrace trace = Workbench.exact(collector,id);
        if (trace == null) throw new EvidenceNotFoundException();
        SavedStory source = new SavedStory(); source.setInstance(trace);
        source.setBuild(TraceEvidenceSupport.buildFor(trace, collector.getStoryEngine().getBuildIdentity()));
        synchronized (trace) { return mapper.readValue(savedStories.exportJson(source), SavedStory.class); }
    }

    StoryObservation compile(SavedStory saved) {
        BuildIdentity build = saved.getBuild();
        if (build == null) {
            build = new BuildIdentity(); build.setAppName(saved.getInstance().getAppName());
            build.setBuildId(saved.getInstance().getBuildId()); build.setVersion(saved.getInstance().getBuildVersion());
            build.setEnvironment(saved.getInstance().getBuildEnvironment());
        }
        // The compiler normally attaches active scenario labels during live finalization. A saved
        // snapshot must keep the labels from the saved execution even if the same ID is active again.
        RequestTrace detached = mapper.convertValue(saved.getInstance(), RequestTrace.class);
        String instanceId = detached.getStoryInstanceId(); detached.setStoryInstanceId(null);
        StoryObservation observation = collector.getStoryEngine().getCompiler().compile(detached, build);
        observation.setStoryInstanceId(instanceId); return observation;
    }

    Map<String, Object> summary(SavedStory saved) {
        RequestTrace trace = saved.getInstance(); Map<String, Object> result = new LinkedHashMap<>();
        result.put("savedId", saved.getSavedId()); result.put("storyInstanceId", InvestigationPrivacy.text(trace.getStoryInstanceId()));
        result.put("title", InvestigationPrivacy.text(saved.getTitle()));
        result.put("method", InvestigationPrivacy.identifier(method(trace))); result.put("route", InvestigationPrivacy.route(trace));
        result.put("appName", InvestigationPrivacy.text(application(saved))); result.put("buildId", InvestigationPrivacy.text(trace.getBuildId()));
        result.put("version", InvestigationPrivacy.text(trace.getBuildVersion() != null ? trace.getBuildVersion()
                : saved.getBuild() == null ? null : saved.getBuild().getVersion()));
        result.put("startedAt", trace.getStartTime()); result.put("completeness", trace.getCompleteness());
        result.put("evidenceFinalized", trace.isEvidenceFinalized());
        result.put("triggerType", trace.getTriggerType().name());
        if ("HTTP".equals(trace.getTriggerType().name())) result.put("httpStatus", trace.getHttpStatus());
        result.put("scenario", InvestigationPrivacy.text(trace.getScenario())); result.put("inputLabel", InvestigationPrivacy.text(trace.getInputLabel()));
        result.put("environmentLabel", InvestigationPrivacy.text(environment(saved))); return result;
    }

    static boolean complete(RequestTrace trace) {
        return trace.isCompleted() && trace.isEvidenceFinalized() && trace.getCompleteness() == StoryCompleteness.COMPLETE
                && trace.getDroppedEventCount() == 0;
    }

    private void explicitMatch(String label, String left, String right, List<String> mismatches, List<String> notes) {
        if (!known(left) || !known(right)) notes.add(label + "未确认，请检查两次执行是否一致。");
        else if (!left.trim().equals(right.trim())) mismatches.add(label + "不同，不能把差异归因于本次修改。");
    }
    private static boolean known(String value) {
        return hasText(value) && !"unknown".equalsIgnoreCase(value) && !"default".equalsIgnoreCase(value)
                && !value.contains("[masked]") && !value.contains("unavailable");
    }
    private static boolean hasText(String value) { return value != null && !value.trim().isEmpty(); }
    private String method(RequestTrace trace) {
        if (trace.getTriggerType() != com.dlz.lens.protocol.model.TriggerType.HTTP) return trace.getTriggerType().name();
        String method = trace.getRequestMethod();
        if (!hasText(method)) return null;
        String normalized = method.trim().toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z][A-Z0-9_-]{0,31}") ? normalized : null;
    }
    private String application(SavedStory saved) {
        String app = saved.getInstance().getAppName();
        return hasText(app) ? app : saved.getBuild() == null ? null : saved.getBuild().getAppName();
    }
    private String environment(SavedStory saved) {
        RequestTrace trace = saved.getInstance();
        if (hasText(trace.getEnvironmentLabel())) return trace.getEnvironmentLabel();
        if (hasText(trace.getBuildEnvironment())) return trace.getBuildEnvironment();
        return saved.getBuild() == null ? null : saved.getBuild().getEnvironment();
    }
    private long count(StoryObservation story, String key) { return story.getMetrics().getOrDefault(key, 0L); }
    private void metric(List<Map<String, Object>> target, String key, String label, long before, long after) {
        Map<String, Object> item = new LinkedHashMap<>(); item.put("key", key); item.put("label", label);
        item.put("before", before); item.put("after", after); item.put("delta", after - before); target.add(item);
    }
    private Set<String> kinds(StoryObservation story) {
        Set<String> result = new TreeSet<>();
        for (StoryFinding finding : story.getFindings()) if (finding.getKind() != null) result.add(finding.getKind().name());
        return result;
    }
    private List<String> difference(Set<String> left, Set<String> right) {
        List<String> result = new ArrayList<>(left); result.removeAll(right); return result;
    }
    private Map<String, Object> divergence(StoryObservation left, StoryObservation right) {
        List<StoryStep> a = left.getCanonicalSteps(), b = right.getCanonicalSteps();
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            StoryStep before = i < a.size() ? a.get(i) : null, after = i < b.size() ? b.get(i) : null;
            if (before != null && after != null && Objects.equals(before.getToken(), after.getToken())) continue;
            Map<String, Object> result = new LinkedHashMap<>(); result.put("index", i);
            result.put("before", step(before)); result.put("after", step(after)); return result;
        }
        return null;
    }
    private Map<String, Object> step(StoryStep step) {
        if (step == null) return null;
        String[] parts = step.getToken() == null ? new String[0] : step.getToken().split("\\|", 3);
        Map<String, Object> result = new LinkedHashMap<>(); result.put("stepId", InvestigationPrivacy.text(step.getStepId()));
        result.put("type", parts.length == 0 ? "UNKNOWN" : InvestigationPrivacy.identifier(parts[0]));
        result.put("operation", parts.length < 2 ? null : InvestigationPrivacy.identifier(parts[1]));
        SourceAnchor anchor = step.getSourceAnchors().getAnchors().stream().max(Comparator.comparingDouble(SourceAnchor::getConfidence)).orElse(null);
        result.put("source", InvestigationPrivacy.source(anchor)); return result;
    }

    public static class EvidenceNotFoundException extends RuntimeException {
        public EvidenceNotFoundException() { super("Saved evidence or request instance was not found"); }
    }
}
