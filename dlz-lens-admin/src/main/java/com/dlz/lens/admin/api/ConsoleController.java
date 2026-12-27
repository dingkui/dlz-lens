package com.dlz.lens.admin.api;

import com.dlz.lens.admin.analysis.*;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlDigestStat;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.security.ConsoleAccessControl;
import com.dlz.lens.admin.storage.InMemoryStorage;
import com.dlz.lens.admin.ws.SqlWebSocketHandler;
import com.dlz.lens.admin.workspace.CaseSql;
import com.dlz.lens.admin.workspace.EvidenceQueryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

/**
 * SQL Console REST API 控制器：提供记录、统计、Trace、故事回放、监控与配置等浏览器查询接口。
 *
 * <p>设计要点：数据来自 {@link AdminEventProcessor} 写入的有界 {@link InMemoryStorage}；所有查询参数做边界与分页保护；未认证/非法参数/不可用状态统一转换为明确的 HTTP 错误响应；WebSocket 在线数等状态也在此暴露。</p>
 */
@RestController
public class ConsoleController {

    private final InMemoryStorage storage;
    private final LensAdminProperties properties;
    private final ObjectProvider<SqlWebSocketHandler> wsHandlerProvider;
    private final ConsoleAccessControl accessControl;
    private final AdminEventProcessor collector;
    private final StoryDiffService storyDiffService = new StoryDiffService();

    public ConsoleController(InMemoryStorage storage, LensAdminProperties properties,
                             ObjectProvider<SqlWebSocketHandler> wsHandlerProvider,
                             AdminEventProcessor collector) {
        this.storage = storage;
        this.properties = properties;
        this.wsHandlerProvider = wsHandlerProvider;
        this.accessControl = new ConsoleAccessControl(properties);
        this.collector = collector;
    }

    /** 当前 WebSocket 连接数（无 websocket 依赖时返回 0） */
    private int wsConnectedCount() {
        SqlWebSocketHandler handler = wsHandlerProvider.getIfAvailable();
        return handler != null ? handler.getConnectedCount() : 0;
    }

    private record Source(String appName, String buildId, String instanceId) {
        static Source of(Map<String,String> q) {
            return new Source(q.get("appName"), q.get("buildId"), q.get("instanceId"));
        }
        private boolean match(String filter, String actual) {
            return filter == null || filter.isBlank() || filter.equals(actual);
        }
        boolean matches(String app, String build, String node) {
            return match(appName,app) && match(buildId,build) && match(instanceId,node);
        }
        boolean matches(SqlRecord r) { return matches(r.getAppName(),r.getBuildId(),r.getInstanceId()); }
    }

    private String getBasePath() {
        return properties.getPath().replaceAll("/+$", "");
    }

    /**
     * 所有 API 都在 /lens/api 下
     */
    @GetMapping("${dlz.lens.path:/lens}/api/ping")
    public Map<String, Object> ping() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("app", properties.getAppName());
        result.put("ok", true);
        result.put("recordCount", storage.size());
        result.put("wsConnected", wsConnectedCount());
        return result;
    }

    @PostMapping("${dlz.lens.path:/lens}/api/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> body,
                                                     HttpServletRequest request) {
        String user = body.getOrDefault("username", "");
        String pass = body.getOrDefault("password", "");
        synchronized(properties.settings()) {
        if (accessControl.credentialsMatch(user, pass)) {
            HttpSession session = request.getSession(true);
            request.changeSessionId();
            accessControl.markAuthenticated(session);
            return ResponseEntity.ok(Collections.singletonMap("ok", true));
        }
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Collections.singletonMap("error", "用户名或密码错误"));
    }

    @GetMapping("${dlz.lens.path:/lens}/api/auth-status")
    public Map<String, Object> authStatus(HttpSession session) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("authRequired", properties.isAuthEnabled());
        result.put("authenticated", accessControl.isAuthenticated(session));
        result.put("insecureLocalMode", properties.isInsecureLocalMode());
        if(accessControl.isAuthenticated(session) && properties.isAuthEnabled()) {
            result.put("username",properties.getUsername()); result.put("canChangePassword",properties.isManagedPassword());
        }
        return result;
    }

    private boolean isAuthenticated(HttpSession session) {
        return accessControl.isAuthenticated(session);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/records")
    public ResponseEntity<Map<String, Object>> getRecords(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) Boolean slow,
            @RequestParam(required = false) Boolean error,
            @RequestParam(required = false) String traceId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String operation,
            @RequestParam Map<String,String> params, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        List<SqlRecord> records;
        if (traceId != null && !traceId.isEmpty()) {
            records = storage.getByTraceId(traceId);
        } else {
            records = storage.getLatest(Integer.MAX_VALUE);
        }
        records = records.stream().filter(Source.of(params)::matches).toList();
        if (Boolean.TRUE.equals(slow)) records = records.stream().filter(SqlRecord::isSlowSql).collect(Collectors.toList());
        if (Boolean.TRUE.equals(error)) records = records.stream().filter(SqlRecord::isError).collect(Collectors.toList());
        if (operation != null && !operation.isEmpty()) records = records.stream().filter(r -> operation.equalsIgnoreCase(r.getOperationType())).collect(Collectors.toList());
        if (keyword != null && !keyword.isEmpty()) {
            String kw = keyword.toLowerCase();
            records = records.stream().filter(r ->
                    (r.getSql() != null && r.getSql().toLowerCase().contains(kw)) ||
                    (r.getCaller() != null && r.getCaller().getClassName() != null && r.getCaller().getClassName().toLowerCase().contains(kw)) ||
                    (r.getCaller() != null && r.getCaller().getMethodName() != null && r.getCaller().getMethodName().toLowerCase().contains(kw))
            ).collect(Collectors.toList());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", records.stream().limit(Math.max(1, Math.min(500, limit))).collect(Collectors.toList()));
        result.put("total", records.size());
        result.put("retainedCount", storage.size());
        return ResponseEntity.ok(result);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/records/{id}")
    public ResponseEntity<SqlRecord> getRecord(@PathVariable String id, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        SqlRecord record = storage.getById(id);
        if (record == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(record);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/stats")
    public ResponseEntity<Map<String, Object>> getStats(@RequestParam Map<String,String> params, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        Map<String, Object> stats = new LinkedHashMap<>();
        Source scope = Source.of(params);
        var records = storage.getLatest(Integer.MAX_VALUE);
        var traces = storage.getAllTraces();
        Set<Source> sources = new LinkedHashSet<>();
        for (var t : traces) sources.add(new Source(t.getAppName(),t.getBuildId(),t.getInstanceId()));
        for (var r : records) sources.add(new Source(r.getAppName(),r.getBuildId(),r.getInstanceId()));
        stats.put("sources", sources);
        var selected = records.stream().filter(scope::matches).toList();
        stats.put("totalRecords", selected.size());
        stats.put("slowCount", selected.stream().filter(SqlRecord::isSlowSql).count());
        stats.put("errorCount", selected.stream().filter(SqlRecord::isError).count());
        stats.put("traceCount", traces.stream().filter(t -> scope.matches(t.getAppName(),t.getBuildId(),t.getInstanceId())).count());
        stats.put("wsConnections", wsConnectedCount());
        stats.put("thresholdMs", properties.getSlowSqlThresholdMs());
        stats.put("appName", properties.getAppName());
        if (collector != null) {
            stats.put("collectorAccepted", collector.getAcceptedCount());
            stats.put("collectorDropped", collector.getDroppedCount());
            stats.put("sanitizationFailures", collector.getSanitizationFailureCount());
            stats.put("queueSize", collector.getQueueSize());
            StoryCatalog catalog = collector.getStoryEngine().getCatalog();
            stats.put("storyFamilyCount", catalog.getFamilies().size());
            stats.put("storyTypeCount", catalog.getTypes().size());
            stats.put("storyRevisionCount", catalog.getRevisions().size());
            stats.put("storyBuildId", collector.getStoryEngine().getBuildIdentity().getBuildId());
            stats.put("storyStoreError", collector.getStoryEngine().getLastStoreError());
            stats.put("consoleStorage", collector.getStorageDiagnostics());
        }

        // 简单的 SQL 类型统计
        Map<String, Long> opStats = new HashMap<>();
        for (SqlRecord r : storage.getLatest(200)) {
            String op = r.getOperationType() != null ? r.getOperationType() : "OTHER";
            opStats.merge(op, 1L, Long::sum);
        }
        stats.put("operationStats", opStats);
        return ResponseEntity.ok(stats);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/traces")
    public ResponseEntity<Map<String, Object>> getTraces(
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) Boolean slow,
            @RequestParam(required = false) Boolean error,
            HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        List<RequestTrace> traces = storage.getAllTraces();
        if (Boolean.TRUE.equals(slow)) traces = traces.stream().filter(RequestTrace::isHasSlowSql).collect(Collectors.toList());
        if (Boolean.TRUE.equals(error)) traces = traces.stream().filter(RequestTrace::isHasError).collect(Collectors.toList());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("traces", traces.stream().limit(Math.max(1, Math.min(200, limit))).collect(Collectors.toList()));
        result.put("total", traces.size());
        return ResponseEntity.ok(result);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/traces/{traceId}")
    public ResponseEntity<RequestTrace> getTrace(@PathVariable String traceId, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        RequestTrace trace = storage.getTrace(traceId);
        if (trace == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(trace);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-families")
    public ResponseEntity<Map<String, Object>> getStoryFamilies(
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "100") int limit, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        List<StoryFamily> families = collector.getStoryEngine().getCatalog().getFamilies();
        families.sort(Comparator.comparingLong(StoryFamily::getLastSeen).reversed());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", 2);
        result.put("build", collector.getStoryEngine().getBuildIdentity());
        result.put("total", families.size());
        result.put("offset", safeOffset(offset));
        result.put("limit", safeLimit(limit));
        result.put("truncated", safeOffset(offset) + safeLimit(limit) < families.size());
        result.put("families", page(families, offset, limit));
        return ResponseEntity.ok(result);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-families/{familyId}")
    public ResponseEntity<StoryFamily> getStoryFamily(@PathVariable String familyId, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        StoryFamily family = collector.getStoryEngine().getCatalog().getFamily(familyId);
        return family == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(family);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-types")
    public ResponseEntity<Map<String, Object>> getStoryTypes(
            @RequestParam(required = false) String familyId,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "100") int limit, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        StoryCatalog catalog = collector.getStoryEngine().getCatalog();
        List<StoryType> types = familyId == null ? catalog.getTypes() : catalog.getTypesByFamily(familyId);
        types.sort(Comparator.comparingLong(StoryType::getLastSeen).reversed());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", types.size());
        result.put("offset", safeOffset(offset));
        result.put("limit", safeLimit(limit));
        result.put("truncated", safeOffset(offset) + safeLimit(limit) < types.size());
        result.put("types", page(types, offset, limit));
        return ResponseEntity.ok(result);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-types/{storyTypeId}")
    public ResponseEntity<StoryType> getStoryType(@PathVariable String storyTypeId, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        StoryType type = collector.getStoryEngine().getCatalog().getType(storyTypeId);
        return type == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(type);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-revisions")
    public ResponseEntity<Map<String, Object>> getStoryRevisions(
            @RequestParam(required = false) String buildId,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "100") int limit, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        StoryCatalog catalog = collector.getStoryEngine().getCatalog();
        List<StoryRevision> revisions = buildId == null ? catalog.getRevisions() : catalog.getRevisionsByBuild(buildId);
        revisions.sort(Comparator.comparingLong(StoryRevision::getLastSeen).reversed());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", revisions.size());
        result.put("offset", safeOffset(offset));
        result.put("limit", safeLimit(limit));
        result.put("truncated", safeOffset(offset) + safeLimit(limit) < revisions.size());
        result.put("revisions", page(revisions, offset, limit));
        return ResponseEntity.ok(result);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-revisions/{revisionId}")
    public ResponseEntity<StoryRevision> getStoryRevision(@PathVariable String revisionId, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        StoryRevision revision = collector.getStoryEngine().getCatalog().getRevision(revisionId);
        return revision == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(revision);
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-diff")
    public ResponseEntity<StoryDiff> getStoryDiff(@RequestParam String beforeBuildId,
                                                   @RequestParam String afterBuildId,
                                                   HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(storyDiffService.compare(
                collector.getStoryEngine().getCatalog(), beforeBuildId, afterBuildId));
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-instances/{storyInstanceId}")
    public ResponseEntity<Map<String, Object>> getStoryInstance(
            @PathVariable String storyInstanceId,
            @RequestHeader(name = "X-Lens-Case-Sql", defaultValue = "false") boolean includeSql,
            HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            var result = new EvidenceQueryService(collector).get(storyInstanceId);
            if(collector.getWorkbench()!=null) collector.getWorkbench().describe((RequestTrace)result.get("instance"),result);
            if (!includeSql) return ResponseEntity.ok(result);
            // The authenticated timeline opts in. Keep values out of regular events, saved stories and MCP.
            RequestTrace trace = (RequestTrace) result.get("instance");
            Map<String, CaseSql> statements = new LinkedHashMap<>();
            synchronized (trace) {
                for (SqlRecord record : trace.getRecords()) {
                    if (record.getId() != null && record.getType() != null && record.getType().isSql())
                        statements.put(record.getId(), CaseSql.retained(record));
                }
            }
            result.put("caseSql", statements);
            return ResponseEntity.ok(result); // ConsoleSecurityFilter supplies Cache-Control: no-store.
        }
        catch (com.dlz.lens.admin.workspace.InvestigationService.EvidenceNotFoundException missing) { return ResponseEntity.notFound().build(); }
    }

    @GetMapping("${dlz.lens.path:/lens}/api/v2/story-doctor")
    public ResponseEntity<Map<String, Object>> getStoryDoctor(HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("storyEnabled", properties.isStoryEnabled());
        result.put("persistenceEnabled", properties.isStoryPersistenceEnabled());
        result.put("storeError", collector.getStoryEngine().getLastStoreError());
        result.put("store", collector.getStoryEngine().getStoreDiagnostics());
        result.put("consoleStorage", collector.getStorageDiagnostics());
        result.put("build", collector.getStoryEngine().getBuildIdentity());
        result.put("completeInstances", storage.getAllTraces().stream().filter(RequestTrace::isBaselineEligible).count());
        result.put("partialInstances", storage.getAllTraces().stream()
                .filter(t -> t.isCompleted() && !t.isBaselineEligible()).count());
        List<SqlRecord> records = storage.getLatest(1000);
        long callerRecords = records.stream().filter(record -> record.getSourceAnchors() != null
                && !record.getSourceAnchors().getAnchors().isEmpty()).count();
        long highConfidenceRecords = records.stream().filter(record -> record.getSourceAnchors() != null
                && record.getSourceAnchors().getAnchors().stream().anyMatch(anchor -> anchor.getConfidence() >= 0.9)).count();
        result.put("callerV2", true);
        result.put("callerCoverage", records.isEmpty() ? 0 : (double) callerRecords / records.size());
        result.put("highConfidenceCallerCoverage", records.isEmpty() ? 0 : (double) highConfidenceRecords / records.size());
        result.put("acceptedEvents", collector.getAcceptedCount());
        result.put("droppedEvents", collector.getDroppedCount());
        result.put("sanitizationFailures", collector.getSanitizationFailureCount());
        result.put("queueDepth", collector.getQueueSize());
        List<StoryType> types = collector.getStoryEngine().getCatalog().getTypes();
        List<StoryRevision> revisions = collector.getStoryEngine().getCatalog().getRevisions();
        long singletonTypes = types.stream().filter(type -> type.getObservationCount() <= 1).count();
        int queryVariantCount = revisions.stream().mapToInt(revision -> revision.getQueryVariantCounts().size()).sum();
        int maxQueryVariants = revisions.stream().mapToInt(revision -> revision.getQueryVariantCounts().size()).max().orElse(0);
        long highCardinalityQueryRevisions = revisions.stream()
                .filter(revision -> revision.getQueryVariantCounts().size() >= 20).count();
        result.put("familyCount", collector.getStoryEngine().getCatalog().getFamilies().size());
        result.put("typeCount", types.size());
        result.put("revisionCount", revisions.size());
        result.put("singletonTypes", singletonTypes);
        result.put("singletonTypeRatio", types.isEmpty() ? 0 : (double) singletonTypes / types.size());
        result.put("queryVariantCount", queryVariantCount);
        result.put("maxQueryVariantsPerRevision", maxQueryVariants);
        result.put("highCardinalityQueryRevisions", highCardinalityQueryRevisions);
        result.put("normalizerVersion", collector.getStoryEngine().getCompiler().normalizerVersion());
        return ResponseEntity.ok(result);
    }

    private int safeOffset(int offset) { return Math.max(0, offset); }
    private int safeLimit(int limit) { return Math.max(1, Math.min(500, limit)); }
    private <T> List<T> page(List<T> items, int offset, int limit) {
        int start = Math.min(safeOffset(offset), items.size());
        int end = Math.min(items.size(), start + safeLimit(limit));
        return new ArrayList<>(items.subList(start, end));
    }

    @GetMapping("${dlz.lens.path:/lens}/api/digests")
    public ResponseEntity<Map<String, Object>> getDigests(
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "count") String sort,
            @RequestParam(required = false) String operation,
            @RequestParam Map<String,String> params, HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if(collector!=null && collector.getWorkbench()!=null && (params.containsKey("from") || params.containsKey("to") ||
                params.containsKey("workbench") || params.containsKey("dataSource"))) {
            var query=new com.dlz.lens.admin.workspace.TraceSearchQuery();
            query.setAppName(params.get("appName"));query.setBuildId(params.get("buildId"));
            query.setInstanceId(params.get("instanceId"));query.setOperation(operation);query.setDataSource(params.get("dataSource"));
            query.setSqlKeyword(params.get("sqlKeyword"));
            try {
                if(params.containsKey("from")) query.setFrom(Long.valueOf(params.get("from")));
                if(params.containsKey("to")) query.setTo(Long.valueOf(params.get("to")));
                return ResponseEntity.ok(collector.getWorkbench().aggregates(query,false,sort,limit));
            } catch(IllegalArgumentException invalid){return ResponseEntity.badRequest().build();}
        }
        Source scope = Source.of(params);
        List<SqlDigestStat> stats = scope.matches(null,null,null) ? storage.getDigestStats(limit, sort)
                : storage.getDigestStats(limit, sort, scope::matches);
        if (operation != null && !operation.isEmpty()) {
            stats = stats.stream().filter(s -> operation.equalsIgnoreCase(s.getOperationType())).collect(Collectors.toList());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("digests", stats);
        return ResponseEntity.ok(result);
    }

    @PostMapping("${dlz.lens.path:/lens}/api/clear")
    public ResponseEntity<Map<String, Object>> clear(HttpSession session,
            @RequestParam(required=false) String appName,
            @RequestParam(defaultValue="false") boolean deleteEntries) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if ((appName != null && appName.isBlank()) || (deleteEntries && appName == null))
            return ResponseEntity.badRequest().body(Map.of("error","请先选择应用"));
        if (collector == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        int kept = collector.cleanup(appName,deleteEntries);
        return ResponseEntity.ok(Map.of("ok",true,"retained",kept));
    }

    @GetMapping("${dlz.lens.path:/lens}/api/config")
    public ResponseEntity<Map<String, Object>> getConfig(HttpSession session) {
        if (!isAuthenticated(session)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("appName", properties.getAppName());
        config.put("path", properties.getPath());
        config.put("wsPath", getBasePath() + "/ws");
        config.put("slowThresholdMs", properties.getSlowSqlThresholdMs());
        config.put("nPlusOneThreshold", properties.getNPlusOneThreshold());
        config.put("storyEnabled", properties.isStoryEnabled());
        config.put("storyPersistenceEnabled", properties.isStoryPersistenceEnabled());
        config.put("buildVersion", properties.getBuildVersion());
        config.put("slowRequestThresholdMs",properties.getSlowRequestThresholdMs());
        config.put("maxExecutions",500);config.put("updateSourceConfigured",false);
        config.put("persistent",properties.getStorage().isEnabled());
        return ResponseEntity.ok(config);
    }
}
