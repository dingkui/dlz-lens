package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Story 编译器：把一个完整的运行时请求实例按确定性规则编译为因果 Story Type。
 *
 * <p>核心思路：</p>
 * <ul>
 * <li>按 lane 组织事件，使用归一化器生成事件 token，并折叠重复块（重复次数只进入指标，不进入路径身份）；</li>
 * <li>主 lane 与异步 lane 以固定规则拼接，生成规范步骤（StoryStep）与因果父关系；</li>
 * <li>在编译过程中确定性地产出 Finding（如 N+1、重复查询、慢调用、事务风险、Redis 重复读）及其证据引用；</li>
 * <li>输出 StoryObservation，后续由 Catalog 归并到 Type/Revision。</li>
 * </ul>
 */
public class StoryCompiler {
    private final EventNormalizer normalizer;
    private final int nPlusOneThreshold;

    public StoryCompiler() { this(new DefaultEventNormalizer(), 5); }
    public StoryCompiler(int nPlusOneThreshold) { this(new DefaultEventNormalizer(), nPlusOneThreshold); }
    public StoryCompiler(EventNormalizer normalizer) { this(normalizer, 5); }
    public StoryCompiler(EventNormalizer normalizer, int nPlusOneThreshold) {
        this.normalizer = normalizer;
        this.nPlusOneThreshold = Math.max(2, nPlusOneThreshold);
    }

/**
 * 把一个完整的请求实例编译为确定性的 StoryObservation：按 lane 生成 token 序列、折叠重复块、产出规范步骤、来源锚点与 Finding；动态值与异步调度不影响行为身份。
 */
    public StoryObservation compile(RequestTrace trace, BuildIdentity build) {
        StoryObservation result = new StoryObservation();
        result.setStoryInstanceId(trace.getStoryInstanceId() == null ? trace.getTraceId() : trace.getStoryInstanceId());
        result.setDistributedTraceId(trace.getDistributedTraceId());
        result.setBuildIdentity(build);
        result.setCompleteness(trace.getCompleteness());
        result.setObservedAt(trace.getEndTime() > 0 ? trace.getEndTime() : System.currentTimeMillis());
        result.setDurationMs(trace.getTotalCostMs());
        result.setError(trace.isHasError());
        result.setScenario(trace.getScenario());
        result.setInputLabel(trace.getInputLabel());
        result.setEnvironment(trace.getEnvironmentLabel() != null && !trace.getEnvironmentLabel().isEmpty() ? trace.getEnvironmentLabel()
                : build == null || build.getEnvironment() == null ? "" : build.getEnvironment());

        String app = build == null || build.getAppName() == null ? appFrom(trace) : build.getAppName();
        String familyKey = familyKey(trace, app);
        result.setFamilyKey(familyKey);
        result.setFamilyId("sf_" + hash(familyKey));

        SourceAnchorSet anchors = collectAnchors(trace);
        result.setSourceAnchors(anchors);
        CompiledGraph graph = compileGraph(trace.getRecords());
        result.setCanonicalSteps(graph.steps);
        result.setCanonicalTokens(graph.tokens);
        result.setMetrics(graph.metrics);
        result.setQueryVariantCounts(graph.queryVariantCounts);
        result.setQueryVariantSignatures(graph.queryVariantSignatures);
        result.setFindings(findings(trace, graph));

        String pathHash = hash(normalizer.version() + "|" + join(graph.tokens));
        String outcome = outcome(trace);
        String variantHash = hash(pathHash + "|" + outcome);
        String implementationHash = hash(implementationMaterial(trace, anchors));
        result.setPathHash(pathHash);
        result.setOutcome(outcome);
        result.setVariantHash(variantHash);
        result.setImplementationHash(implementationHash);
        result.setStoryTypeId("st_" + hash(result.getFamilyId() + "|" + variantHash));

        boolean eligible = trace.isBaselineEligible();
        result.setBaselineEligible(eligible);
        if (!eligible) result.setRejectionReason(trace.isCompleted() ? "PARTIAL_EVIDENCE" : "INSTANCE_NOT_FINALIZED");
        return result;
    }

    public String normalizerVersion() { return normalizer.version(); }

    private SourceAnchorSet collectAnchors(RequestTrace trace) {
        SourceAnchorSet anchors = SourceAnchorSet.empty();
        if (trace.getEntryClassName() != null) {
            SourceAnchor entryAnchor = new SourceAnchor();
            entryAnchor.setRole(SourceAnchorRole.BUSINESS_ORIGIN);
            entryAnchor.setProvenance(SourceAnchorProvenance.REQUEST_HANDLER);
            entryAnchor.setClassName(trace.getEntryClassName());
            entryAnchor.setMethodName(trace.getEntryMethodName());
            entryAnchor.setConfidence(1.0);
            entryAnchor.setSelectionReason("Spring HandlerMethod selected for the inbound route");
            anchors.add(entryAnchor);
        }
        for (SqlRecord record : trace.getRecords()) mergeAnchors(anchors, record.getSourceAnchors());
        return anchors;
    }

    private CompiledGraph compileGraph(List<SqlRecord> records) {
        CompiledGraph graph = new CompiledGraph();
        if (records == null || records.isEmpty()) {
            add(graph, syntheticStep("main:lane", "main", "LANE:main", Collections.emptyList()));
            graph.metrics.put("EVENT.count", 0L);
            return graph;
        }

        Map<String, List<SqlRecord>> grouped = new HashMap<>();
        for (SqlRecord record : records) {
            grouped.computeIfAbsent(nonBlank(record.getLaneId(), "main"), ignored -> new ArrayList<>()).add(record);
            increment(graph.metrics, "EVENT.count", 1);
            increment(graph.metrics, categoryMetric(record), 1);
            NormalizedEvent normalized = normalizer.normalizeEvent(record);
            increment(graph.metrics, "TOKEN|" + normalized.getIdentityToken(), 1);
            recordQueryVariant(graph, normalized);
        }

        Map<String, LaneDraft> lanes = new HashMap<>();
        Map<String, StepDraft> rawToStep = new HashMap<>();
        for (Map.Entry<String, List<SqlRecord>> entry : grouped.entrySet()) {
            LaneDraft lane = new LaneDraft(entry.getKey());
            for (SqlRecord record : orderedLaneRecords(entry.getValue())) {
                String token = normalizer.normalizeEvent(record).getIdentityToken();
                StepDraft current = lane.steps.isEmpty() ? null : lane.steps.get(lane.steps.size() - 1);
                if (current == null || !current.token.equals(token)) {
                    current = new StepDraft(token);
                    lane.steps.add(current);
                }
                current.add(record);
                rawToStep.put(record.getId(), current);
            }
            lanes.put(entry.getKey(), lane);
        }
        for (LaneDraft lane : lanes.values()) collapseRepeatedBlocks(lane, rawToStep);
        for (LaneDraft lane : lanes.values()) {
            for (int i = 0; i < lane.steps.size(); i++) {
                lane.steps.get(i).lane = lane;
                lane.steps.get(i).localIndex = i;
            }
        }
        for (LaneDraft lane : lanes.values()) lane.descriptor = laneDescriptor(lane, rawToStep, new HashSet<>());

        Map<String, LaneDraft> canonicalLanes = new TreeMap<>();
        for (LaneDraft lane : lanes.values()) {
            LaneDraft existing = canonicalLanes.get(lane.descriptor);
            if (existing == null) canonicalLanes.put(lane.descriptor, lane);
            else existing.merge(lane);
        }

        LaneDraft main = canonicalLanes.remove("main");
        if (main == null) main = new LaneDraft("main");
        appendMain(graph, main);
        for (LaneDraft lane : canonicalLanes.values()) appendAsync(graph, lane, rawToStep);
        return graph;
    }

    /** Every occurrence in a folded block maps to the canonical step in this story. */
    public Map<String,String> eventSteps(List<SqlRecord> records) {
        return compileGraph(records).eventSteps;
    }

    private List<SqlRecord> orderedLaneRecords(List<SqlRecord> records) {
        Map<String, SqlRecord> byId = new HashMap<>();
        for (SqlRecord record : records) byId.put(record.getId(), record);
        Map<String, List<SqlRecord>> children = new HashMap<>();
        List<SqlRecord> roots = new ArrayList<>();
        for (SqlRecord record : records) {
            if (record.getParentEventId() != null && byId.containsKey(record.getParentEventId())) {
                children.computeIfAbsent(record.getParentEventId(), ignored -> new ArrayList<>()).add(record);
            } else roots.add(record);
        }
        Comparator<SqlRecord> stable = Comparator.comparingInt(SqlRecord::getSeqInTrace)
                .thenComparing(record -> normalizer.normalizeEvent(record).getIdentityToken())
                .thenComparing(SqlRecord::getId);
        roots.sort(stable);
        for (List<SqlRecord> next : children.values()) next.sort(stable);
        List<SqlRecord> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (SqlRecord root : roots) appendRaw(root, children, visited, ordered);
        for (SqlRecord record : records) if (!visited.contains(record.getId())) appendRaw(record, children, visited, ordered);
        return ordered;
    }

    private void appendRaw(SqlRecord record, Map<String, List<SqlRecord>> children,
                           Set<String> visited, List<SqlRecord> ordered) {
        if (record == null || !visited.add(record.getId())) return;
        ordered.add(record);
        List<SqlRecord> next = children.get(record.getId());
        if (next != null) for (SqlRecord child : next) appendRaw(child, children, visited, ordered);
    }

    /** Collapses adjacent repeated subsequences such as A-B-A-B into A-B with occurrence metrics. */
    private void collapseRepeatedBlocks(LaneDraft lane, Map<String, StepDraft> rawToStep) {
        int index = 0;
        while (index < lane.steps.size()) {
            int blockLength = repeatedBlockLength(lane.steps, index);
            if (blockLength <= 0) { index++; continue; }
            int repeatCount = 1;
            while (sameBlock(lane.steps, index, index + repeatCount * blockLength, blockLength)) repeatCount++;
            for (int repeat = 1; repeat < repeatCount; repeat++) {
                for (int offset = 0; offset < blockLength; offset++) {
                    StepDraft target = lane.steps.get(index + offset);
                    StepDraft source = lane.steps.get(index + repeat * blockLength + offset);
                    target.merge(source);
                    for (SqlRecord record : source.records) rawToStep.put(record.getId(), target);
                }
            }
            lane.steps.subList(index + blockLength, index + repeatCount * blockLength).clear();
            index += blockLength;
        }
    }

    private int repeatedBlockLength(List<StepDraft> steps, int start) {
        int remaining = steps.size() - start;
        for (int length = 1; length <= remaining / 2; length++) {
            if (sameBlock(steps, start, start + length, length)) return length;
        }
        return -1;
    }

    private boolean sameBlock(List<StepDraft> steps, int left, int right, int length) {
        if (right < 0 || right + length > steps.size()) return false;
        for (int i = 0; i < length; i++) {
            if (!Objects.equals(steps.get(left + i).token, steps.get(right + i).token)) return false;
        }
        return true;
    }

    private String laneDescriptor(LaneDraft lane, Map<String, StepDraft> rawToStep, Set<String> visiting) {
        if ("main".equals(lane.originalId)) return "main";
        if (lane.descriptor != null) return lane.descriptor;
        if (!visiting.add(lane.originalId)) return "async@cycle#" + hash(lane.content());
        SqlRecord first = lane.firstRecord();
        StepDraft parent = first == null ? null : rawToStep.get(first.getParentEventId());
        String parentLocator = "root";
        if (parent != null && parent.lane != null) {
            String parentLane = laneDescriptor(parent.lane, rawToStep, visiting);
            parentLocator = parentLane + ":" + parent.localIndex;
        }
        visiting.remove(lane.originalId);
        return "async@" + parentLocator + "#" + hash(lane.content());
    }

    private void appendMain(CompiledGraph graph, LaneDraft lane) {
        StoryStep marker = syntheticStep("main:lane", "main", "LANE:main", Collections.emptyList());
        add(graph, marker);
        String parent = marker.getStepId();
        for (int i = 0; i < lane.steps.size(); i++) {
            StoryStep step = lane.steps.get(i).toStoryStep("main:" + i, "main", Collections.singletonList(parent));
            add(graph, step);
            for (SqlRecord record : lane.steps.get(i).records)
                if (record.getId() != null) graph.eventSteps.put(record.getId(), step.getStepId());
            parent = step.getStepId();
        }
    }

    private void appendAsync(CompiledGraph graph, LaneDraft lane, Map<String, StepDraft> rawToStep) {
        String stableLane = "async-" + hash(lane.descriptor).substring(0, 8);
        SqlRecord first = lane.firstRecord();
        StepDraft parentDraft = first == null ? null : rawToStep.get(first.getParentEventId());
        String parentLocator = parentDraft == null || parentDraft.lane == null ? "root" : canonicalStepId(parentDraft);
        StoryStep fork = syntheticStep(stableLane + ":fork", stableLane,
                "ASYNC_FORK|parent=" + parentLocator,
                "root".equals(parentLocator) ? Collections.emptyList() : Collections.singletonList(parentLocator));
        fork.setOccurrenceCount(lane.mergedLaneCount);
        add(graph, fork);
        StoryStep marker = syntheticStep(stableLane + ":lane", stableLane, "LANE:async",
                Collections.singletonList(fork.getStepId()));
        marker.setOccurrenceCount(lane.mergedLaneCount);
        add(graph, marker);
        String parent = marker.getStepId();
        for (int i = 0; i < lane.steps.size(); i++) {
            StoryStep step = lane.steps.get(i).toStoryStep(stableLane + ":" + i, stableLane,
                    Collections.singletonList(parent));
            add(graph, step);
            for (SqlRecord record : lane.steps.get(i).records)
                if (record.getId() != null) graph.eventSteps.put(record.getId(), step.getStepId());
            parent = step.getStepId();
        }
        StoryStep join = syntheticStep(stableLane + ":join", stableLane,
                "ASYNC_JOIN|story-finalization", Collections.singletonList(parent));
        join.setOccurrenceCount(lane.mergedLaneCount);
        add(graph, join);
        increment(graph.metrics, "ASYNC_LANE.count", lane.mergedLaneCount);
    }

    private String canonicalStepId(StepDraft draft) {
        if (draft == null || draft.lane == null) return "root";
        if ("main".equals(draft.lane.descriptor)) return "main:" + draft.localIndex;
        return "async-" + hash(draft.lane.descriptor).substring(0, 8) + ":" + draft.localIndex;
    }

    private StoryStep syntheticStep(String id, String lane, String token, List<String> parents) {
        StoryStep step = new StoryStep();
        step.setStepId(id);
        step.setLaneId(lane);
        step.setToken(token);
        step.setParentStepIds(parents);
        return step;
    }

    private void add(CompiledGraph graph, StoryStep step) {
        graph.steps.add(step);
        graph.tokens.add(step.getToken());
    }

    private List<StoryFinding> findings(RequestTrace trace, CompiledGraph graph) {
        Map<String, StoryFinding> findings = new LinkedHashMap<>();
        Map<String, StoryStep> sqlAggregates = new LinkedHashMap<>();
        for (StoryStep step : graph.steps) {
            if (!step.getToken().startsWith("SQL|")) continue;
            StoryStep aggregate = sqlAggregates.get(step.getToken());
            if (aggregate == null) {
                aggregate = new StoryStep();
                aggregate.setToken(step.getToken());
                aggregate.setOccurrenceCount(0);
                aggregate.setSourceAnchors(SourceAnchorSet.empty());
                sqlAggregates.put(step.getToken(), aggregate);
            }
            aggregate.setOccurrenceCount(aggregate.getOccurrenceCount() + step.getOccurrenceCount());
            aggregate.setTotalDurationMs(aggregate.getTotalDurationMs() + step.getTotalDurationMs());
            aggregate.setMaxDurationMs(Math.max(aggregate.getMaxDurationMs(), step.getMaxDurationMs()));
            for (SourceAnchor anchor : step.getSourceAnchors().getAnchors()) {
                aggregate.getSourceAnchors().add(anchor);
            }
        }
        for (StoryStep aggregate : sqlAggregates.values()) {
            if (aggregate.getOccurrenceCount() >= 2) addFinding(findings, FindingKind.REPEATED_QUERY,
                    aggregate, aggregate.getOccurrenceCount(), "INFO");
            if (aggregate.getOccurrenceCount() >= nPlusOneThreshold) addFinding(findings, FindingKind.N_PLUS_ONE,
                    aggregate, aggregate.getOccurrenceCount(), "WARN");
        }
        for (SqlRecord record : trace.getRecords()) {
            StoryStep step = findStep(graph.steps, normalizer.normalizeEvent(record).getIdentityToken());
            if (record.getTags() != null) {
                if (record.getTags().contains("TX_HTTP_RISK")) addFinding(findings,
                        FindingKind.TRANSACTION_RISK, step, 1, "WARN");
                if (record.getTags().contains("TX_LARGE")) addFinding(findings,
                        FindingKind.LONG_TRANSACTION, step, 1, "WARN");
                if (record.getTags().contains("SLOW")) addFinding(findings,
                        record.getType() == ExecuteType.METHOD ? FindingKind.SLOW_METHOD
                                : record.getType() == ExecuteType.HTTP ? FindingKind.SLOW_HTTP
                                : record.getType() == ExecuteType.REDIS ? FindingKind.SLOW_REDIS : FindingKind.SLOW_SQL,
                        step, 1, "WARN");
            }
            if (record.getType() == ExecuteType.TX && record.getOperationType() != null
                    && record.getOperationType().toUpperCase(Locale.ROOT).startsWith("ROLLBACK")) {
                addFinding(findings, FindingKind.ROLLBACK, step, 1, "ERROR");
            }
            if (record.isError()) addFinding(findings, FindingKind.ERROR, step, 1, "ERROR");
        }
        if (trace.isHasError()) addFinding(findings, FindingKind.ERROR, null, 1, "ERROR");
        addRedisReadFindings(findings, trace);
        for (StoryFinding finding : findings.values()) enrichFinding(finding, trace);
        return new ArrayList<>(findings.values());
    }

    private void addRedisReadFindings(Map<String, StoryFinding> findings, RequestTrace trace) {
        Map<String, List<SqlRecord>> groups = new LinkedHashMap<>();
        for (SqlRecord record : trace.getRecords()) {
            if (record.getType() != ExecuteType.REDIS || !isRedisRead(record.getOperationType())
                    || record.getRedisKeyFingerprint() == null || record.getRedisKeyFingerprint().isEmpty()) continue;
            String key = record.getOperationType().toUpperCase(Locale.ROOT) + "|" + record.getRedisKeyFingerprint();
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(record);
        }
        Map<String, List<SqlRecord>> repeated = new LinkedHashMap<>();
        for (Map.Entry<String, List<SqlRecord>> entry : groups.entrySet()) {
            if (entry.getValue().size() < nPlusOneThreshold) continue;
            String token = normalizer.normalizeEvent(entry.getValue().get(0)).getIdentityToken();
            repeated.computeIfAbsent(token, ignored -> new ArrayList<>()).addAll(entry.getValue());
        }
        for (Map.Entry<String, List<SqlRecord>> entry : repeated.entrySet()) {
            StoryFinding finding = new StoryFinding(); finding.setKind(FindingKind.REDIS_REPEATED_READ);
            finding.setKey("REDIS_REPEATED_READ|" + hash(entry.getKey()));
            // Key fingerprints are instance evidence and never part of canonical story identity.
            finding.setToken(entry.getKey());
            finding.setSeverity("WARN");
            fillEvidence(finding, entry.getValue(), trace);
            finding.setExplanation("Repeated Redis reads of the same salted key fingerprint; inspect caching or request-local reuse. Field/member arguments are not compared.");
            findings.put(finding.getKey(), finding);
        }
    }

    private boolean isRedisRead(String operation) {
        if (operation == null) return false;
        return Arrays.asList("GET", "MGET", "HGET", "HMGET", "HGETALL", "EXISTS", "LRANGE", "SMEMBERS", "ZRANGE", "ZSCORE", "SCARD", "LLEN", "TTL", "PTTL").contains(operation.toUpperCase(Locale.ROOT));
    }

    private void enrichFinding(StoryFinding finding, RequestTrace trace) {
        if (finding.getKind() == FindingKind.REDIS_REPEATED_READ) return;
        List<SqlRecord> evidence = new ArrayList<>();
        for (SqlRecord record : trace.getRecords()) {
            if (!Objects.equals(finding.getToken(), normalizer.normalizeEvent(record).getIdentityToken())) continue;
            Set<String> tags = record.getTags() == null ? Collections.emptySet() : new HashSet<>(record.getTags());
            switch (finding.getKind()) {
                case N_PLUS_ONE: case REPEATED_QUERY:
                    if (record.getType() != null && record.getType().isSql()) evidence.add(record); break;
                case SLOW_METHOD:
                    if (record.getType() == ExecuteType.METHOD && tags.contains("SLOW")) evidence.add(record); break;
                case SLOW_SQL: case SLOW_HTTP: case SLOW_REDIS:
                    if (record.getType() != ExecuteType.METHOD && tags.contains("SLOW")) evidence.add(record); break;
                case TRANSACTION_RISK:
                    if (tags.contains("TX_HTTP_RISK")) evidence.add(record); break;
                case LONG_TRANSACTION:
                    if (tags.contains("TX_LARGE")) evidence.add(record); break;
                case ROLLBACK:
                    if (record.getType() == ExecuteType.TX && upper(record.getOperationType()).startsWith("ROLLBACK")) evidence.add(record); break;
                case ERROR:
                    if (record.isError()) evidence.add(record); break;
                default: break;
            }
        }
        fillEvidence(finding, evidence, trace);
        finding.setExplanation(finding.getKind() == FindingKind.N_PLUS_ONE
                ? "Repeated normalized query shape meets the configured threshold; verify whether the calls can be batched. This is a runtime suspicion, not proof of a database relationship."
                : evidence.isEmpty() ? "Request-level failure with no corresponding captured operation; inspect inbound exception details."
                : "Derived from " + evidence.size() + " captured operation(s); follow event IDs and source anchors to verify the cause.");
    }

    private String upper(String value) { return value == null ? "" : value.toUpperCase(Locale.ROOT); }

    private void fillEvidence(StoryFinding finding, List<SqlRecord> records, RequestTrace trace) {
        finding.setOccurrenceCount(records.isEmpty() ? finding.getOccurrenceCount() : records.size());
        long cost = 0, allCost = 0;
        SourceAnchorSet anchors = SourceAnchorSet.empty();
        Set<String> transactions = new LinkedHashSet<>();
        for (SqlRecord record : records) {
            cost += Math.max(0, record.getCostMs()); mergeAnchors(anchors, record.getSourceAnchors());
            if (finding.getEvidence().size() < 100) finding.getEvidence().add(StoryFindingEvidence.from(record));
            else finding.setEvidenceTruncated(true);
            if (record.getTransactionId() != null) transactions.add(record.getTransactionId());
        }
        Map<String, StoryTransactionScope> scopes = new LinkedHashMap<>();
        for (SqlRecord record : trace.getRecords()) {
            allCost += Math.max(0, record.getCostMs());
            if (record.getTransactionId() != null && transactions.contains(record.getTransactionId())) {
                if (finding.getTransactionStartedAt() == 0 || record.getTimestamp() < finding.getTransactionStartedAt()) finding.setTransactionStartedAt(record.getTimestamp());
                finding.setTransactionEndedAt(Math.max(finding.getTransactionEndedAt(), record.getTimestamp() + Math.max(0, record.getCostMs())));
                StoryTransactionScope scope = scopes.computeIfAbsent(record.getTransactionId(), ignored -> {
                    StoryTransactionScope item = new StoryTransactionScope(); item.setTransactionId(record.getTransactionId()); return item;
                });
                if (scope.getStartedAt() == 0 || record.getTimestamp() < scope.getStartedAt()) scope.setStartedAt(record.getTimestamp());
                scope.setEndedAt(Math.max(scope.getEndedAt(), record.getTimestamp() + Math.max(0, record.getCostMs())));
                if (scope.getEventIds().size() < 100) scope.getEventIds().add(record.getId()); else scope.setEventIdsTruncated(true);
                if (record.getType() == ExecuteType.TX) {
                    if (upper(record.getOperationType()).startsWith("BEGIN")) scope.setBeginObserved(true);
                    if (upper(record.getOperationType()).startsWith("COMMIT") || upper(record.getOperationType()).startsWith("ROLLBACK")) scope.setCompletionObserved(true);
                }
            }
        }
        finding.setTransactionScopes(new ArrayList<>(scopes.values()));
        finding.setTransactionIds(new ArrayList<>(transactions)); finding.setSourceAnchors(anchors);
        finding.setTotalDurationMs(cost); finding.setDurationContributionRatio(allCost == 0 ? 0 : (double) cost / allCost);
    }

    private StoryStep findStep(List<StoryStep> steps, String token) {
        for (StoryStep step : steps) if (Objects.equals(token, step.getToken())) return step;
        return null;
    }

    private void addFinding(Map<String, StoryFinding> target, FindingKind kind,
                            StoryStep step, long count, String severity) {
        String token = step == null ? "story" : step.getToken();
        String key = kind.name() + "|" + hash(token);
        StoryFinding finding = target.get(key);
        if (finding == null) {
            finding = new StoryFinding();
            finding.setKind(kind);
            finding.setKey(key);
            finding.setSeverity(severity);
            finding.setToken(token);
            finding.setSourceAnchors(step == null ? SourceAnchorSet.empty() : step.getSourceAnchors());
            target.put(key, finding);
        }
        finding.setOccurrenceCount(Math.max(finding.getOccurrenceCount(), count));
        if (step != null) finding.setTotalDurationMs(Math.max(finding.getTotalDurationMs(), step.getTotalDurationMs()));
    }

    private String categoryMetric(SqlRecord record) {
        ExecuteType type = record.getType();
        if (type == null) return "OTHER.count";
        if (type.isSql()) return "SQL.count";
        if (type == ExecuteType.HTTP) return "HTTP.count";
        if (type == ExecuteType.TX) return "TX.count";
        if (type == ExecuteType.REDIS) return "REDIS.count";
        if (type == ExecuteType.MQ) return "MQ.count";
        if (type == ExecuteType.LOG) return "LOG.count";
        return type.name() + ".count";
    }

    private void increment(Map<String, Long> values, String key, long delta) {
        values.put(key, values.getOrDefault(key, 0L) + delta);
    }

    private void recordQueryVariant(CompiledGraph graph, NormalizedEvent normalized) {
        if (normalized.getQueryVariantId() == null) return;
        increment(graph.queryVariantCounts, normalized.getQueryVariantId(), 1);
        graph.queryVariantSignatures.put(normalized.getQueryVariantId(), normalized.getQueryVariantSignature());
    }

    private void mergeAnchors(SourceAnchorSet target, SourceAnchorSet source) {
        if (source == null) return;
        for (SourceAnchor anchor : source.getAnchors()) target.add(anchor);
    }

    private static String familyKey(RequestTrace trace, String app) {
        String route = DefaultEventNormalizer.normalizePath(trace.getRouteTemplate() == null
                ? stripQuery(trace.getRequestUrl()) : trace.getRouteTemplate());
        String entry = nonBlank(trace.getEntryClassName(), "unknown") + "." + nonBlank(trace.getEntryMethodName(), "unknown");
        return app + "|" + trace.getTriggerType().name() + "|"
                + nonBlank(trace.getRequestMethod(), "UNKNOWN") + "|" + route + "|" + entry;
    }

    /** Rebuild the same type key for older stored summaries which only recorded a path hash. */
    public static String storedType(RequestTrace trace, String pathHash) {
        String family = "sf_" + hash(familyKey(trace,trace.getAppName()));
        return "st_" + hash(family + "|" + hash(pathHash + "|" + outcome(trace)));
    }

    private static String outcome(RequestTrace trace) {
        if ("BusinessFailure".equals(trace.getRequestErrorType())) return "BUSINESS_FAILURE";
        if (trace.getRequestErrorType() != null) return "EXCEPTION:" + trace.getRequestErrorType();
        if (trace.getTriggerType() != com.dlz.lens.protocol.model.TriggerType.HTTP) return "RETURNED";
        if (trace.getHttpStatus() > 0) return "HTTP:" + (trace.getHttpStatus() / 100) + "xx";
        return trace.isHasError() ? "ERROR" : "SUCCESS";
    }

    private String implementationMaterial(RequestTrace trace, SourceAnchorSet anchors) {
        List<String> values = new ArrayList<>();
        if (trace.getEntryClassName() != null) values.add(trace.getEntryClassName() + "." + trace.getEntryMethodName());
        for (SourceAnchor anchor : anchors.getAnchors()) if (anchor.getConfidence() >= 0.7) values.add(anchor.stableKey());
        Collections.sort(values);
        return join(values);
    }

    private String appFrom(RequestTrace trace) {
        List<SqlRecord> records = trace.getRecords();
        return records.isEmpty() || records.get(0).getAppName() == null ? "default" : records.get(0).getAppName();
    }

    private static String stripQuery(String url) {
        if (url == null) return "/";
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }

    private static String nonBlank(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private String join(Collection<String> values) { return String.join("\u001f", values); }

    public static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 12; i++) out.append(String.format(Locale.ROOT, "%02x", digest[i]));
            return out.toString();
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class CompiledGraph {
        final Map<String,String> eventSteps = new LinkedHashMap<>();
        private final List<StoryStep> steps = new ArrayList<>();
        private final List<String> tokens = new ArrayList<>();
        private final Map<String, Long> metrics = new LinkedHashMap<>();
        private final Map<String, Long> queryVariantCounts = new LinkedHashMap<>();
        private final Map<String, String> queryVariantSignatures = new LinkedHashMap<>();
    }

    private final class LaneDraft {
        private final String originalId;
        private final List<StepDraft> steps = new ArrayList<>();
        private String descriptor;
        private long mergedLaneCount = 1;

        private LaneDraft(String originalId) { this.originalId = originalId; }
        private String content() {
            List<String> tokens = new ArrayList<>();
            for (StepDraft step : steps) tokens.add(step.token);
            return join(tokens);
        }
        private SqlRecord firstRecord() {
            return steps.isEmpty() || steps.get(0).records.isEmpty() ? null : steps.get(0).records.get(0);
        }
        private void merge(LaneDraft other) {
            mergedLaneCount += other.mergedLaneCount;
            for (int i = 0; i < Math.min(steps.size(), other.steps.size()); i++) steps.get(i).merge(other.steps.get(i));
        }
    }

    private static final class StepDraft {
        private final String token;
        private final List<SqlRecord> records = new ArrayList<>();
        private final SourceAnchorSet anchors = SourceAnchorSet.empty();
        private LaneDraft lane;
        private int localIndex;
        private long duration;
        private long maxDuration;

        private StepDraft(String token) { this.token = token; }
        private void add(SqlRecord record) {
            records.add(record);
            duration += Math.max(0, record.getCostMs());
            maxDuration = Math.max(maxDuration, Math.max(0, record.getCostMs()));
            if (record.getSourceAnchors() != null) {
                for (SourceAnchor anchor : record.getSourceAnchors().getAnchors()) anchors.add(anchor);
            }
        }
        private void merge(StepDraft other) {
            records.addAll(other.records);
            duration += other.duration;
            maxDuration = Math.max(maxDuration, other.maxDuration);
            for (SourceAnchor anchor : other.anchors.getAnchors()) anchors.add(anchor);
        }
        private StoryStep toStoryStep(String id, String laneId, List<String> parents) {
            StoryStep step = new StoryStep();
            step.setStepId(id);
            step.setLaneId(laneId);
            step.setToken(token);
            step.setParentStepIds(parents);
            step.setOccurrenceCount(records.size());
            step.setTotalDurationMs(duration);
            step.setMaxDurationMs(maxDuration);
            step.setSourceAnchors(anchors);
            return step;
        }
    }
}
