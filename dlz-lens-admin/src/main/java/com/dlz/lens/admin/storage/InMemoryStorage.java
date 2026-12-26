package com.dlz.lens.admin.storage;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.feature.SqlDigest;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlDigestStat;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.CallerInfo;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.transport.EventBatch;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * 内存环形缓冲区存储（默认实现）：使用 ArrayDeque + ReentrantLock 实现线程安全的有界缓冲，超出容量自动丢弃最旧记录。
 *
 * <p>功能：按 traceId 聚合为 {@link RequestTrace}；维护按 ID/轨迹/慢记录索引；聚合 SQL Digest 统计；检测 N+1 查询与事务风险；对延迟分类；支持数据恢复（快照导入）与完成态去重。有界策略保证内存可控。</p>
 */
public class InMemoryStorage {

    private final int maxRecords;
    private final int maxTraces;
    private final long slowSqlThresholdMs;
    private final int nPlusOneThreshold;
    private final long largeTxDurationMs;
    private final int largeTxStatementCount;

    /** 记录环形缓冲：头部是最新的 */
    private final ArrayDeque<SqlRecord> records = new ArrayDeque<>();
    /** trace 聚合 */
    private final ConcurrentHashMap<String, RequestTrace> traces = new ConcurrentHashMap<>();
    /** Queue overload can happen before the trace aggregate exists. */
    private final ConcurrentHashMap<String, Integer> pendingDroppedByStory = new ConcurrentHashMap<>();
    /** trace 顺序：头部是最新的 */
    private final ArrayDeque<String> traceOrder = new ArrayDeque<>();
    /** N+1 检测：traceId -> SQL模式(归一化前缀) -> 出现次数 */
    private final ConcurrentHashMap<String, Map<String, Integer>> sqlPatternCounts = new ConcurrentHashMap<>();
    /** 热点 SQL 聚合：sqlDigest -> 统计 */
    private final ConcurrentHashMap<String, SqlDigestStat> digestStats = new ConcurrentHashMap<>();
    /** 事务风险检测：transactionId -> 事务统计 */
    private final ConcurrentHashMap<String, TxStat> txStats = new ConcurrentHashMap<>();

    private final ReentrantLock lock = new ReentrantLock();

    /** 统计 */
    private final AtomicLongSeq idGenerator = new AtomicLongSeq();
    private volatile long droppedCount;

    public InMemoryStorage(AdminProcessingConfig config) {
        this.maxRecords = config.getMaxRecords();
        this.maxTraces = config.getMaxTraces();
        this.slowSqlThresholdMs = config.getSlowSqlThresholdMs();
        this.nPlusOneThreshold = config.getNPlusOneThreshold();
        this.largeTxDurationMs = config.getLargeTxDurationMs();
        this.largeTxStatementCount = config.getLargeTxStatementCount();
    }

    public InMemoryStorage(int maxRecords, int maxTraces) {
        this.maxRecords = maxRecords;
        this.maxTraces = maxTraces;
        this.slowSqlThresholdMs = 1000L;
        this.nPlusOneThreshold = 4;
        this.largeTxDurationMs = 2000L;
        this.largeTxStatementCount = 20;
    }

    /**
     * 添加记录 - 环形缓冲淘汰，按 traceId 聚合到 RequestTrace
     * 自动判断慢SQL和N+1
     */
    public void record(SqlRecord record) {
        record(record, true);
    }

    public void record(SqlRecord record, boolean attachToTrace) {
        if (record == null) return;

        // 分配数字序号
        record.setSeq(idGenerator.next());

        classifyLatency(record);

        // N+1 检测：同traceId下同SQL前缀出现超过阈值
        detectNPlusOne(record);

        // 事务风险检测：事务内调HTTP / 大事务
        detectTransactionRisks(record);

        // 热点 SQL 聚合（sqlDigest）
        aggregateDigest(record);

        lock.lock();
        try {
            // 添加到头部
            records.addFirst(record);
            // 淘汰最旧的
            while (records.size() > maxRecords) {
                records.removeLast();
                droppedCount++;
            }
        } finally {
            lock.unlock();
        }

        // 聚合到 trace
        if (attachToTrace && storyKey(record) != null) {
            aggregateTrace(record);
        }
    }

    private void classifyLatency(SqlRecord record) {
        if (record.blockingRedisCommand()) {
            record.setSlowSql(false);
            if (record.getTags() != null) {
                record.setTags(new ArrayList<>(record.getTags()));
                record.getTags().removeAll(Arrays.asList("SLOW", "SLOW_REDIS", "REDIS_WAIT", "REDIS_WAIT_OVERRUN"));
            }
            record.addTag("REDIS_WAIT");
        }
        if (record.exceedsSlowThreshold(slowSqlThresholdMs)) {
            record.setSlowSql(true);
            record.addTag("SLOW");
            if (record.getType() == ExecuteType.REDIS) record.addTag("SLOW_REDIS");
            if (record.blockingRedisCommand()) record.addTag("REDIS_WAIT_OVERRUN");
        }
    }

    /** Restores sanitized persisted records without allocating new identities or duplicating trace evidence. */
    public void restoreRecords(List<SqlRecord> persisted) {
        if (persisted == null) return;
        List<SqlRecord> ordered = persisted.stream().filter(Objects::nonNull)
                .sorted(Comparator.comparingLong(SqlRecord::getSeq)).collect(Collectors.toList());
        lock.lock();
        try {
            records.clear(); digestStats.clear();
            int from = Math.max(0, ordered.size() - maxRecords);
            for (int i = from; i < ordered.size(); i++) {
                SqlRecord record = ordered.get(i);
                if (record.blockingRedisCommand()) classifyLatency(record);
                idGenerator.ensureAtLeast(record.getSeq());
                records.addFirst(record); aggregateDigest(record);
            }
        } finally { lock.unlock(); }
    }

    /** Keeps a bounded cache of finalized request snapshots, retaining original request and event identifiers. */
    public void restoreTraces(List<RequestTrace> persisted) {
        if (persisted == null) return;
        List<RequestTrace> ordered = persisted.stream().filter(Objects::nonNull)
                .filter(t -> t.getStoryInstanceId() != null && t.isEvidenceFinalized())
                .sorted(Comparator.comparingLong(RequestTrace::getEndTime)).collect(Collectors.toList());
        synchronized (traceOrder) {
            traces.clear(); traceOrder.clear(); sqlPatternCounts.clear();
            for (int i = Math.max(0, ordered.size() - maxTraces); i < ordered.size(); i++) {
                RequestTrace trace = ordered.get(i);
                trace.repairDuplicateEvents();
                if (trace.getRecords().stream().anyMatch(SqlRecord::blockingRedisCommand)) {
                    trace.getRecords().stream().filter(SqlRecord::blockingRedisCommand).forEach(this::classifyLatency);
                    int slow = (int) trace.getRecords().stream().filter(SqlRecord::isSlowSql).count();
                    trace.setSlowSqlCount(slow);
                    trace.setHasSlowSql(slow > 0);
                }
                traces.put(trace.getStoryInstanceId(), trace); traceOrder.addFirst(trace.getStoryInstanceId());
                for (SqlRecord record : trace.getRecords()) idGenerator.ensureAtLeast(record.getSeq());
            }
        }
    }

    /**
     * N+1 检测：同一 trace 内相同 SQL 模式（sqlDigest 归一化）出现超过阈值
     */
    private void detectNPlusOne(SqlRecord record) {
        String traceId = storyKey(record);
        if (traceId == null || record.getSql() == null) return;
        if (!isSqlRecord(record)) return;

        String pattern = SqlDigest.normalize(record.getSql());
        if (pattern.isEmpty()) return;
        Map<String, Integer> patternCounts = sqlPatternCounts.computeIfAbsent(traceId, k -> new ConcurrentHashMap<>());
        int count = patternCounts.merge(pattern, 1, Integer::sum);

        if (count >= nPlusOneThreshold) {
            record.setNPlusOneSuspected(true);
            record.addTag("N_PLUS_1");
            record.addIssue("N+1查询：相同SQL模式在同一请求中执行了" + count + "次");
        }
    }

    private boolean isSqlRecord(SqlRecord record) {
        if (record.getType() != null) {
            return record.getType().isSql();
        }
        // 通过 operationType 判断
        String op = record.getOperationType();
        return op == null || !op.equals("BEGIN") && !op.equals("COMMIT") && !op.equals("ROLLBACK");
    }

    /**
     * 事务风险检测：
     * 1) 事务内调用 HTTP（TX_HTTP_RISK）——事务中执行远程调用会长时间持有数据库连接；
     * 2) 大事务（TX_LARGE）——事务持续时间 / 语句数 / 累计耗时超过阈值。
     */
    private void detectTransactionRisks(SqlRecord record) {
        String txId = record.getTransactionId();
        if (txId == null) return;

        // 事务内调 HTTP
        if (record.getType() == ExecuteType.HTTP) {
            record.addTag("TX_HTTP_RISK");
            record.addIssue("事务内调用HTTP：事务中执行了HTTP调用，可能长时间持有数据库连接");
        }

        String op = record.getOperationType();
        if ("BEGIN".equals(op)) {
            TxStat stat = new TxStat();
            stat.startTime = record.getTimestamp();
            txStats.put(txId, stat);
            return;
        }
        if ("COMMIT".equals(op) || "ROLLBACK".equals(op)) {
            TxStat stat = txStats.remove(txId);
            if (stat != null) {
                long duration = Math.max(0, record.getTimestamp() - stat.startTime);
                boolean large = duration >= largeTxDurationMs
                        || stat.statementCount >= largeTxStatementCount
                        || stat.totalCostMs >= largeTxDurationMs;
                if (large) {
                    record.addTag("TX_LARGE");
                    record.addIssue("大事务：事务持续" + duration + "ms，执行" + stat.statementCount
                            + "条语句，累计耗时" + stat.totalCostMs + "ms");
                }
            }
            return;
        }
        if (record.getType() == ExecuteType.TX) return;
        // 普通语句：累计统计
        TxStat stat = txStats.get(txId);
        if (stat != null) {
            stat.statementCount++;
            stat.totalCostMs += Math.max(0, record.getCostMs());
        }
    }

    /** 事务统计（用于大事务检测） */
    private static class TxStat {
        long startTime;
        int statementCount;
        long totalCostMs;
    }

    /**
     * 热点 SQL 聚合：按 sqlDigest 归一化模式累计执行次数/耗时/慢错。
     */
    private void aggregateDigest(SqlRecord record) {
        aggregateDigest(record, digestStats);
    }

    private void aggregateDigest(SqlRecord record, java.util.Map<String, SqlDigestStat> target) {
        if (record.getSql() == null || record.getSql().isEmpty()) return;
        if (!isSqlRecord(record)) return;
        String digest = SqlDigest.normalize(record.getSql());
        if (digest.isEmpty()) return;

        SqlDigestStat stat = target.computeIfAbsent(digest, k -> {
            SqlDigestStat s = new SqlDigestStat();
            s.setDigest(digest);
            s.setSampleSql(truncate(record.getSql(), 300));
            s.setOperationType(record.getOperationType());
            CallerInfo caller = record.getCaller();
            if (caller != null && caller.getClassName() != null) {
                s.setCaller(caller.getClassName() + "." + caller.getMethodName());
            }
            return s;
        });

        stat.setCount(stat.getCount() + 1);
        stat.setTotalCostMs(stat.getTotalCostMs() + Math.max(0, record.getCostMs()));
        stat.setMaxCostMs(Math.max(stat.getMaxCostMs(), Math.max(0, record.getCostMs())));
        stat.setAvgCostMs(stat.getTotalCostMs() / stat.getCount());
        if (record.isSlowSql()) stat.setSlowCount(stat.getSlowCount() + 1);
        if (!record.isSuccess()) stat.setErrorCount(stat.getErrorCount() + 1);
        if (record.isNPlusOneSuspected()) stat.setNPlusOneSuspected(true);
        stat.setLastTimestamp(Math.max(stat.getLastTimestamp(), record.getTimestamp()));
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    public boolean alreadyInCompletedTrace(SqlRecord record) {
        String key = storyKey(record);
        RequestTrace trace = key == null ? null : traces.get(key);
        return trace != null && trace.isCompleted() && trace.containsEvent(record.getId());
    }

    private void aggregateTrace(SqlRecord record) {
        String traceId = storyKey(record);
        RequestTrace trace = getOrCreateTrace(traceId);
        trace.setStoryInstanceId(traceId);
        trace.setDistributedTraceId(record.getTraceId());
        trace.setSegmentId(record.getSegmentId());
        if (trace.getAppName() == null) trace.setAppName(record.getAppName());
        if (trace.getBuildId() == null) trace.setBuildId(record.getBuildId());
        if (trace.getInstanceId() == null) trace.setInstanceId(record.getInstanceId());
        if (trace.getRequestUrl() == null) trace.setRequestUrl(record.getRequestUrl());
        if (trace.getRequestMethod() == null) trace.setRequestMethod(record.getRequestMethod());
        if (trace.getStartTime() == 0) {
            trace.setStartTime(record.getTimestamp());
        }
        trace.addRecord(record);
    }

    /** Completes a request story even when the request executed no SQL. */
    public void completeTrace(String traceId, String requestUrl, String requestMethod,
                              long startTime, long endTime, long totalCostMs, int httpStatus,
                              String errorType, String errorMessage) {
        completeTrace(traceId, traceId, null, requestUrl, requestMethod, null, null, null,
                startTime, endTime, totalCostMs, httpStatus, errorType, errorMessage);
    }

    public void completeTrace(String storyInstanceId, String distributedTraceId, String segmentId,
                              String requestUrl, String requestMethod, String routeTemplate,
                              String entryClassName, String entryMethodName,
                              long startTime, long endTime, long totalCostMs, int httpStatus,
                              String errorType, String errorMessage) {
        if (storyInstanceId == null) return;
        RequestTrace trace = getOrCreateTrace(storyInstanceId);
        trace.setStoryInstanceId(storyInstanceId);
        trace.setDistributedTraceId(distributedTraceId);
        trace.setSegmentId(segmentId);
        trace.setRequestUrl(requestUrl);
        trace.setRequestMethod(requestMethod);
        trace.setRouteTemplate(routeTemplate);
        trace.setEntryClassName(entryClassName);
        trace.setEntryMethodName(entryMethodName);
        trace.setStartTime(startTime);
        trace.complete(endTime, totalCostMs, httpStatus, errorType, errorMessage);
    }

    /** On unpinning a case that aged out, release its snapshot back into the bounded window. */
    public synchronized void releaseFavorite(RequestTrace snapshot) {
        String id=snapshot.getStoryInstanceId();
        if(traces.containsKey(id)) return;
        synchronized(traceOrder) {
            if(traceOrder.size()>=maxTraces) {
                String oldest=traceOrder.removeLast();
                sqlPatternCounts.remove(oldest);
                traces.remove(oldest);
            }
            traces.put(id,snapshot);
            traceOrder.addLast(id);
        }
    }
    private synchronized RequestTrace getOrCreateTrace(String traceId) {
        RequestTrace trace = traces.get(traceId);
        if (trace != null) return trace;

        RequestTrace created = new RequestTrace(traceId);
        Integer pendingDrops = pendingDroppedByStory.remove(traceId);
        if (pendingDrops != null) {
            for (int i = 0; i < pendingDrops; i++) created.markDroppedEvent();
        }
        RequestTrace existing = traces.putIfAbsent(traceId, created);
        if (existing != null) return existing;

        synchronized (traceOrder) {
            traceOrder.addFirst(traceId);
            while (traceOrder.size() > maxTraces) {
                String oldest = traceOrder.removeLast();
                traces.remove(oldest);
                sqlPatternCounts.remove(oldest);
            }
        }
        return created;
    }

    /** Snapshot before journal recovery. A full window intentionally excludes older facts. */
    public Predicate<EventBatch> restoredWindow() {
        List<SqlRecord> events = getLatest(maxRecords);
        List<RequestTrace> requests = getAllTraces();
        Set<String> eventIds = events.stream().map(SqlRecord::getId).collect(Collectors.toSet());
        Set<String> requestIds = requests.stream().filter(RequestTrace::isEvidenceFinalized)
                .map(RequestTrace::getStoryInstanceId).collect(Collectors.toSet());
        long oldestEvent = events.size() < maxRecords ? Long.MIN_VALUE :
                events.stream().mapToLong(SqlRecord::getTimestamp).min().orElse(Long.MIN_VALUE);
        long oldestRequest = requestIds.size() < maxTraces ? Long.MIN_VALUE :
                requests.stream().mapToLong(RequestTrace::getEndTime).min().orElse(Long.MIN_VALUE);
        return batch -> batch.getEvents().stream().allMatch(event ->
                eventIds.contains(event.getId()) || event.getTimestamp() < oldestEvent)
                && batch.getCompletions().stream().allMatch(request ->
                requestIds.contains(request.getStoryInstanceId()) || request.getEndTime() < oldestRequest);
    }

    /**
     * 获取最新 N 条记录（按时间倒序）
     */
    public List<SqlRecord> getLatest(int limit) {
        lock.lock();
        try {
            return records.stream().limit(limit).collect(Collectors.toList());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 按 ID 查询记录
     */
    public SqlRecord getById(String id) {
        if (id == null) return null;
        lock.lock();
        try {
            for (SqlRecord r : records) {
                if (id.equals(r.getId())) {
                    return r;
                }
            }
        } finally {
            lock.unlock();
        }
        return null;
    }

    /**
     * 按 traceId 查询记录列表
     */
    public List<SqlRecord> getByTraceId(String traceId) {
        if (traceId == null) return Collections.emptyList();
        lock.lock();
        try {
            return records.stream()
                    .filter(r -> traceId.equals(r.getStoryInstanceId()) || traceId.equals(r.getTraceId()))
                    .sorted(Comparator.comparingInt(SqlRecord::getSeqInTrace))
                    .collect(Collectors.toList());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 获取慢SQL记录
     */
    public List<SqlRecord> getSlowRecords(int limit) {
        lock.lock();
        try {
            return records.stream()
                    .filter(SqlRecord::isSlowSql)
                    .limit(limit)
                    .collect(Collectors.toList());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 获取错误记录
     */
    public List<SqlRecord> getErrorRecords(int limit) {
        lock.lock();
        try {
            return records.stream()
                    .filter(r -> !r.isSuccess())
                    .limit(limit)
                    .collect(Collectors.toList());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 当前记录数
     */
    public int size() {
        lock.lock();
        try {
            return records.size();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 清空所有记录和trace
     */
    public synchronized void cleanup(RunCleanup plan) {
        synchronized (traceOrder) {
            traceOrder.removeIf(id -> {
                RequestTrace trace = traces.get(id);
                if (trace != null && !plan.remove(trace.getAppName(), id)) return false;
                traces.remove(id);
                pendingDroppedByStory.remove(id);
                sqlPatternCounts.remove(id);
                return true;
            });
        }
        lock.lock();
        try {
            records.removeIf(r -> plan.remove(r.getAppName(),storyKey(r)));
            digestStats.clear();
            records.descendingIterator().forEachRemaining(this::aggregateDigest);
        } finally { lock.unlock(); }
    }

    public void clear() {
        lock.lock();
        try {
            records.clear();
        } finally {
            lock.unlock();
        }
        traces.clear();
        pendingDroppedByStory.clear();
        synchronized (traceOrder) {
            traceOrder.clear();
        }
        sqlPatternCounts.clear();
        digestStats.clear();
        txStats.clear();
        droppedCount = 0;
    }

    /**
     * 获取所有 trace
     */
    public List<RequestTrace> getAllTraces() {
        synchronized (traceOrder) {
            return traceOrder.stream()
                    .map(traces::get)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());
        }
    }

    /**
     * 获取最新 N 个 trace
     */
    public List<RequestTrace> getLatestTraces(int limit) {
        synchronized (traceOrder) {
            return traceOrder.stream()
                    .limit(limit)
                    .map(traces::get)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());
        }
    }

    /**
     * 热点 SQL 聚合统计（按 sqlDigest）。
     * @param limit 返回条数
     * @param sort 排序：count（次数）/ cost（总耗时）/ avg（平均耗时），默认 count
     */
    public List<SqlDigestStat> getDigestStats(int limit, String sort) {
        return sortedDigests(digestStats.values(),limit,sort);
    }

    public List<SqlDigestStat> getDigestStats(int limit, String sort, java.util.function.Predicate<SqlRecord> matches) {
        var scoped = new java.util.HashMap<String,SqlDigestStat>();
        var recent = getLatest(Integer.MAX_VALUE);
        for (int i=recent.size()-1; i>=0; i--) {
            var record = recent.get(i);
            if (matches.test(record)) aggregateDigest(record, scoped);
        }
        return sortedDigests(scoped.values(),limit,sort);
    }

    private List<SqlDigestStat> sortedDigests(java.util.Collection<SqlDigestStat> values, int limit, String sort) {
        Comparator<SqlDigestStat> cmp;
        if ("cost".equalsIgnoreCase(sort)) {
            cmp = Comparator.comparingLong(SqlDigestStat::getTotalCostMs);
        } else if ("avg".equalsIgnoreCase(sort)) {
            cmp = Comparator.comparingLong(SqlDigestStat::getAvgCostMs);
        } else {
            cmp = Comparator.comparingLong(SqlDigestStat::getCount);
        }
        return values.stream()
                .sorted(cmp.reversed().thenComparing(SqlDigestStat::getLastTimestamp, Comparator.reverseOrder()))
                .limit(Math.max(1, Math.min(limit, 500)))
                .collect(Collectors.toList());
    }

    /**
     * 按 traceId 获取 trace
     */
    public RequestTrace getTrace(String traceId) {
        if (traceId == null) return null;
        RequestTrace direct = traces.get(traceId);
        if (direct != null) return direct;
        for (RequestTrace trace : traces.values()) {
            if (traceId.equals(trace.getDistributedTraceId())) return trace;
        }
        return null;
    }

    /** Marks an instance partial when overload or sanitization drops an event. */
    public synchronized void markDroppedEvent(String storyInstanceId) {
        if (storyInstanceId == null) return;
        RequestTrace trace = traces.get(storyInstanceId);
        if (trace != null) {
            trace.markDroppedEvent();
        } else {
            pendingDroppedByStory.merge(storyInstanceId, 1, Integer::sum);
        }
    }

    public synchronized void markDroppedEvents(String storyInstanceId, int count) {
        if (storyInstanceId == null || count <= 0) return;
        RequestTrace trace = traces.get(storyInstanceId);
        if (trace != null) {
            trace.markDroppedEvents(count);
        } else {
            pendingDroppedByStory.merge(storyInstanceId, count,
                    (left, right) -> (int) Math.min(Integer.MAX_VALUE, (long) left + right));
        }
    }

    /** Remote agents do not retain traces locally, so completion consumes pending loss evidence here. */
    public synchronized int takePendingDroppedEventCount(String storyInstanceId) {
        if (storyInstanceId == null) return 0;
        Integer count = pendingDroppedByStory.remove(storyInstanceId);
        return count == null ? 0 : Math.max(0, count);
    }

    public void markTimedOut(String storyInstanceId) {
        RequestTrace trace = traces.get(storyInstanceId);
        if (trace != null) trace.markTimedOut();
    }

    private String storyKey(SqlRecord record) {
        if (record == null) return null;
        return record.getStoryInstanceId() != null ? record.getStoryInstanceId() : record.getTraceId();
    }

    /**
     * 获取丢弃的记录数
     */
    public long getDroppedCount() {
        return droppedCount;
    }

    /**
     * 简单的原子long序列号生成器（避免java.util.concurrent.atomic.AtomicLong在GWT等环境不兼容）
     */
    private static class AtomicLongSeq {
        private long value;
        synchronized long next() { return ++value; }
        synchronized void ensureAtLeast(long minimum) { value = Math.max(value, minimum); }
    }
}
