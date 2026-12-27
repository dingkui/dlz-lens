package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.analysis.StoryCompiler;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.storage.InMemoryStorage;
import com.dlz.lens.protocol.model.BuildIdentity;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 请求检索服务：对留存请求做多条件过滤、匹配与摘要输出；先校验查询边界与时长范围，过滤完成后再分页，避免先分页导致漏检或越界。
 */
public class TraceSearchService {
    private final InMemoryStorage storage;
    private StoryCompiler compiler;
    private BuildIdentity build;
    private static final Set<String> FINDINGS = new HashSet<>(Arrays.asList(
            "FAILED", "EXECUTION_ERROR", "BUSINESS_FAILURE", "ERROR", "SLOW", "N_PLUS_ONE", "TX_HTTP_RISK", "LARGE_TRANSACTION", "REPEATED_READ", "SLOW_METHOD", "SLOW_REDIS"));
    public TraceSearchService(InMemoryStorage storage) { this.storage = storage; }
    public TraceSearchService(InMemoryStorage storage, StoryCompiler compiler, BuildIdentity build) {
        this(storage); this.compiler = compiler; this.build = build;
    }
    public Map<String, Object> search(TraceSearchQuery q) {
        validate(q);
        if (text(q.getTriggerType())) com.dlz.lens.protocol.model.TriggerType.valueOf(q.getTriggerType());
        List<RequestTrace> retained = storage.getAllTraces();
        List<RequestTrace> matching = retained.stream().filter(t -> matches(t, q))
                .sorted(Comparator.comparingLong(RequestTrace::getStartTime).reversed()
                        .thenComparing(t -> String.valueOf(t.getStoryInstanceId())))
                .collect(Collectors.toList());
        if (q.isRepresentative()) {
            var chosen = new LinkedHashSet<RequestTrace>();
            matching.stream().filter(t -> finding(t,"FAILED")).findFirst().ifPresent(chosen::add);
            var successes = matching.stream().filter(t -> t.isEvidenceFinalized() && !finding(t,"FAILED")
                    && ("HTTP".equals(t.getTriggerType().name()) ? t.getHttpStatus() >= 200 && t.getHttpStatus() < 400 : t.isCompleted()))
                    .sorted(Comparator.comparingLong(RequestTrace::getTotalCostMs)).toList();
            if (!successes.isEmpty()) chosen.add(successes.get((successes.size()-1)/2));
            matching.stream().max(Comparator.comparingLong(RequestTrace::getTotalCostMs)).ifPresent(chosen::add);
            matching = new ArrayList<>(chosen);
        }
        int offset = Math.min(q.getOffset(), matching.size());
        int end = Math.min(matching.size(), offset + q.getLimit());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traces", matching.subList(offset, end).stream().map(TraceSearchService::summary).collect(Collectors.toList()));
        result.put("total", matching.size()); result.put("retainedCount", retained.size());
        result.put("offset", q.getOffset()); result.put("limit", q.getLimit());
        result.put("hasMore", end < matching.size());
        result.put("applications", retained.stream().map(RequestTrace::getAppName)
                .filter(name -> name != null && !name.isBlank()).distinct().sorted().toList());
        result.put("scope", "RETAINED_REQUESTS");
        return result;
    }
    private long slowRequestMs = Long.MAX_VALUE;
    TraceSearchService slowRequests(long threshold) {
        slowRequestMs = Math.max(1, threshold);
        return this;
    }
    private void validate(TraceSearchQuery q) { validate(q, 200); }
    void validate(TraceSearchQuery q, int max) {
        if (q == null || q.getOffset() < 0 || q.getLimit() < 1 || q.getLimit() > max)
            throw new IllegalArgumentException("offset must be >= 0; limit must be 1.." + max);
        if (q.getMinDurationMs() != null && q.getMinDurationMs() < 0
                || q.getMaxDurationMs() != null && q.getMaxDurationMs() < 0
                || q.getMinDurationMs() != null && q.getMaxDurationMs() != null && q.getMinDurationMs() > q.getMaxDurationMs()
                || q.getFrom() != null && q.getTo() != null && q.getFrom() > q.getTo())
            throw new IllegalArgumentException("Invalid duration/time range");
        if (text(q.getStatus()) && !q.getStatus().matches("[1-5](?:xx|[0-9]{2})"))
            throw new IllegalArgumentException("status must be 200..599 or 1xx..5xx");
        if (text(q.getFinding()) && !FINDINGS.contains(q.getFinding().toUpperCase(Locale.ROOT)))
            throw new IllegalArgumentException("Unknown finding");
    }
    boolean matches(RequestTrace t, TraceSearchQuery q) {
        if (text(q.getStoryInstanceId()) && !q.getStoryInstanceId().equals(t.getStoryInstanceId())) return false;
        if (!contains(t.getRequestUrl(), q.getEndpoint()) && !contains(t.getRouteTemplate(), q.getEndpoint())
                && !contains(t.getEntryMethodName(), q.getEndpoint())) return false;
        return remaining(t, q);
    }
    private boolean remaining(RequestTrace t, TraceSearchQuery q) {
        if (text(q.getStoryTypeId()) && !q.getStoryTypeId().equals(t.getObservedTypeId())) return false;
        if (text(q.getEntryId()) && !q.getEntryId().equals(BusinessCatalog.entryId(t))) return false;
        if (text(q.getPathId()) && !q.getPathId().equals(t.getCatalogPathId())) return false;
        if (text(q.getEnvironment()) && !q.getEnvironment().equals(t.getBuildEnvironment())) return false;
        if (text(q.getDistributedTraceId()) && !q.getDistributedTraceId().equals(t.getDistributedTraceId())) return false;
        if (text(q.getTriggerType()) && !t.getTriggerType().name().equals(q.getTriggerType())) return false;
        if (text(q.getMethod()) && !q.getMethod().equalsIgnoreCase(t.getRequestMethod())) return false;
        if (text(q.getInstanceId()) && !q.getInstanceId().equals(t.getInstanceId())) return false;
        if (text(q.getBuildId()) && !q.getBuildId().equals(t.getBuildId())) return false;
        if (text(q.getAppName()) && !q.getAppName().equals(t.getAppName())) return false;
        if (text(q.getCompleteness()) && !q.getCompleteness().equalsIgnoreCase(String.valueOf(t.getCompleteness()))) return false;
        if (q.getMinDurationMs() != null && t.getTotalCostMs() < q.getMinDurationMs()) return false;
        if (q.getMaxDurationMs() != null && t.getTotalCostMs() > q.getMaxDurationMs()) return false;
        if (q.getFrom() != null && t.getStartTime() < q.getFrom()) return false;
        if (q.getTo() != null && t.getStartTime() > q.getTo()) return false;
        if (text(q.getStatus())) {
            String status = q.getStatus();
            if (status.endsWith("xx") ? t.getHttpStatus() / 100 != status.charAt(0) - '0'
                    : t.getHttpStatus() != Integer.parseInt(status)) return false;
        }
        if (text(q.getFinding()) && !finding(t, q.getFinding().toUpperCase(Locale.ROOT))) return false;
        if (text(q.getKeyword())) {
            for (String token : q.getKeyword().strip().split("\\s+"))
                if (!matchesToken(t,token)) return false;
        }
        return true;
    }
    private boolean matchesToken(RequestTrace t, String token) {
        return contains(t.getStoryInstanceId(), token) || contains(t.getDistributedTraceId(), token)
                || contains(t.getAppName(), token) || contains(t.getInstanceId(), token)
                || contains(t.getBuildId(), token) || contains(t.getBuildVersion(), token)
                || contains(t.getRequestMethod(), token) || contains(t.getRequestUrl(), token) || contains(t.getRouteTemplate(), token)
                || contains(t.getRequestErrorMessage(), token) || contains(t.getRequestErrorType(), token)
                || contains(t.getEntryClassName(), token) || contains(t.getEntryMethodName(), token)
                || t.getRecords().stream().anyMatch(r -> contains(r.getSql(), token)
                    || contains(r.getDataSourceName(), token) || contains(r.getErrorType(), token)
                    || contains(r.getErrorMessage(), token)
                    || r.getCaller() != null && (contains(r.getCaller().getClassName(), token)
                    || contains(r.getCaller().getMethodName(), token) || contains(ExecutionView.location(r), token)));
    }
    private boolean finding(RequestTrace t, String kind) {
        switch (kind) {
            case "FAILED": return t.getHttpStatus() >= 400 || t.getRequestErrorType() != null;
            case "EXECUTION_ERROR": return !finding(t,"BUSINESS_FAILURE")
                    && (t.isHasError() || text(t.getRequestErrorType()) || t.getHttpStatus()>=400
                    || t.getRecords().stream().anyMatch(r -> !r.isSuccess() || "ROLLBACK".equals(r.getOperationType())));
            case "BUSINESS_FAILURE": return "BusinessFailure".equals(t.getRequestErrorType());
            case "ERROR": return t.isHasError();
            case "SLOW": return t.getTotalCostMs() >= slowRequestMs || t.isHasSlowSql() || finding(t, "SLOW_METHOD");
            case "SLOW_METHOD": return t.getRecords().stream().anyMatch(r ->
                    r.getType() == com.dlz.lens.protocol.model.ExecuteType.METHOD && r.isSlowSql());
            case "N_PLUS_ONE": return t.isHasNPlusOne();
            case "TX_HTTP_RISK": return t.isHasTxHttpRisk();
            case "LARGE_TRANSACTION": return t.isHasLargeTx();
            default:
                if (compiler != null) return compiler.compile(t, TraceEvidenceSupport.buildFor(t, build)).getFindings().stream()
                        .anyMatch(f -> String.valueOf(f.getKind()).equals(kind) || String.valueOf(f.getKind()).equals("REDIS_" + kind));
                return t.getRecords().stream().anyMatch(r -> r.getTags() != null &&
                        r.getTags().stream().anyMatch(tag -> tag.equals(kind) || tag.equals("REDIS_" + kind)));
        }
    }
    private static boolean text(String s) { return s != null && !s.trim().isEmpty(); }
    public static Map<String, Object> summary(RequestTrace t) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("entryId", BusinessCatalog.entryId(t));
        item.put("pathId", t.getCatalogPathId());
        item.put("storyTypeId", t.getObservedTypeId());
        item.put("environment", t.getBuildEnvironment());
        item.put("gitCommit", t.getGitCommit());
        item.put("triggerType", t.getTriggerType().name());
        item.put("traceId", t.getTraceId()); item.put("storyInstanceId", t.getStoryInstanceId());
        item.put("distributedTraceId", t.getDistributedTraceId()); item.put("requestUrl", t.getRequestUrl());
        item.put("requestMethod", t.getRequestMethod()); item.put("routeTemplate", t.getRouteTemplate());
        item.put("startTime", t.getStartTime()); item.put("totalCostMs", t.getTotalCostMs());
        if ("HTTP".equals(t.getTriggerType().name())) item.put("httpStatus", t.getHttpStatus());
        item.put("requestErrorType", t.getRequestErrorType());
        item.put("sqlCount", t.getSqlCount()); item.put("hasSlowSql", t.isHasSlowSql()); item.put("hasError", t.isHasError());
        item.put("hasNPlusOne", t.isHasNPlusOne()); item.put("hasTxHttpRisk", t.isHasTxHttpRisk()); item.put("hasLargeTx", t.isHasLargeTx());
        item.put("instanceId", t.getInstanceId()); item.put("buildVersion",t.getBuildVersion());
        item.put("buildId", t.getBuildId()); item.put("appName", t.getAppName()); item.put("completeness", t.getCompleteness());
        item.put("evidenceFinalized", t.isEvidenceFinalized()); item.put("droppedEventCount", t.getDroppedEventCount());
        return item;
    }
    private static boolean contains(String haystack, String needle) {
        return !text(needle) || haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }
}
