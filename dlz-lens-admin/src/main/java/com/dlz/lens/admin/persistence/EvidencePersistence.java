package com.dlz.lens.admin.persistence;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.ingestion.SqlEventListener;
import com.dlz.lens.admin.ingestion.TraceFinalizationListener;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Getter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 证据查询索引持久化：维护派生查询索引，已接受的原始批次仍是恢复日志。
 *
 * <p>提供事件/Trace 的持久化与读取、失败记录、按保留策略清理、清空证据、诊断输出；查询结果做有界与脱敏处理；关闭时先排空数据库再释放。</p>
 */
public final class EvidencePersistence implements AutoCloseable {
    private static final String EVENTS = "events", TRACES = "request-traces";
    @Getter private final EvidenceDatabase database;
    private final AdminEventProcessor collector;
    private final int maxRecords, maxTraces, retentionDays;
    private final ObjectMapper mapper =
            new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    @Getter private final SavedStoryStore savedStories;
    private final AtomicLong failures = new AtomicLong();
    private volatile String lastError;
    private final SqlEventListener events = this::persistEvent;
    private final TraceFinalizationListener traces = this::persistTrace;
    private final Runnable clear = this::clearEvidence;

    public EvidencePersistence(
            EvidenceDatabase database,
            AdminEventProcessor collector,
            LensAdminProperties properties)
            throws Exception {
        this.database = database;
        this.collector = collector;
        LensAdminProperties.StorageProperties config = properties.getStorage();
        this.maxRecords =
                positive(
                        config.getMaxRecords() == null
                                ? properties.getMaxRecords()
                                : config.getMaxRecords(),
                        "max-records");
        this.maxTraces =
                positive(
                        config.getMaxTraces() == null
                                ? properties.getMaxTraces()
                                : config.getMaxTraces(),
                        "max-traces");
        this.retentionDays = positive(config.getRetentionDays(), "retention-days");
        this.savedStories = new SavedStoryStore(database, retentionDays);
        database.retain("saved-evidence", SavedStoryStore.MAX_SAVED, retentionDays);
        if(database.split()==null) {
        database.retain(EVENTS, maxRecords, retentionDays);
        database.retain(TRACES, maxTraces, retentionDays);
        List<SqlRecord> restoredEvents = new ArrayList<>();
        for (EvidenceDatabase.Document item : database.list(EVENTS, properties.getMaxRecords()))
            restoredEvents.add(readEvent(mapper.readTree(item.getJson())));
        List<RequestTrace> restoredTraces = new ArrayList<>();
        for (EvidenceDatabase.Document item : database.list(TRACES, properties.getMaxTraces()))
            restoredTraces.add(readTrace(item.getJson()));
        collector.getStorage().restoreRecords(restoredEvents);
        collector.getStorage().restoreTraces(restoredTraces);
        }
        if (!properties.isPerformanceEnabled()) {
            collector.addListener(events);
            collector.addTraceFinalizationListener(traces);
        }
        collector.addClearListener(clear);
        collector.setCleanupJournal(this::cleanup);
        collector.setStorageDiagnostics(this::diagnostics);
        collector.addShutdownListener(this::closeDatabaseAfterDrain);
    }

    private static int positive(int value, String name) {
        if (value < 1)
            throw new IllegalArgumentException("Console storage " + name + " must be positive");
        return value;
    }

    private void persistEvent(SqlRecord record) {
        try {
            database.put(EVENTS, record.getId(), eventJson(record), record.getTimestamp());
            database.retain(EVENTS, maxRecords, retentionDays);
            lastError = null;
        } catch (Exception failure) {
            failed(failure);
        }
    }

    private void persistTrace(RequestTrace trace) {
        if (!trace.isEvidenceFinalized()) return;
        try {
            database.put(
                    TRACES,
                    trace.getStoryInstanceId(),
                    traceJson(trace),
                    trace.getEndTime() > 0 ? trace.getEndTime() : System.currentTimeMillis());
            // persistEvent already stores and trims each event. Rewriting the full trace here
            // turns a late event into thousands of separate SQLite transactions.
            database.retain(TRACES, maxTraces, retentionDays);
            lastError = null;
        } catch (Exception failure) {
            failed(failure);
        }
    }

    private void failed(Exception failure) {
        failures.incrementAndGet();
        lastError = failure.getClass().getSimpleName();
    }

    private String eventJson(SqlRecord record) throws Exception {
        ObjectNode json = mapper.valueToTree(record);
        json.put("_lensStorageSeq", record.getSeq());
        return mapper.writeValueAsString(json);
    }

    private SqlRecord readEvent(JsonNode json) throws Exception {
        SqlRecord record = mapper.treeToValue(json, SqlRecord.class);
        record.setSeq(json.path("_lensStorageSeq").asLong());
        return record;
    }

    private String traceJson(RequestTrace trace) throws Exception {
        ObjectNode json = mapper.valueToTree(trace);
        com.fasterxml.jackson.databind.node.ArrayNode records = mapper.createArrayNode();
        for (SqlRecord record : trace.getRecords()) records.add(mapper.readTree(eventJson(record)));
        json.set("records", records);
        return mapper.writeValueAsString(json);
    }

    private RequestTrace readTrace(String json) throws Exception {
        JsonNode tree = mapper.readTree(json);
        RequestTrace trace = mapper.treeToValue(tree, RequestTrace.class);
        List<SqlRecord> records = new ArrayList<>();
        for (JsonNode record : tree.path("records")) records.add(readEvent(record));
        trace.setRecords(records);
        return trace;
    }

    private void cleanup(com.dlz.lens.admin.storage.RunCleanup plan) {
        if (database.split()!=null) {
            database.split().cleanup(plan);
            return;
        }
        synchronized (database) {
            database.transaction(() -> {
                try {
                    var traces = database.list(TRACES,100000);
                    for (var doc : traces) plan.consider(readTrace(doc.getJson()));
                    for (var doc : traces) {
                        var trace = mapper.readTree(doc.getJson());
                        if (plan.remove(trace.path("appName").asText(null),doc.getId())) database.delete(TRACES,doc.getId());
                    }
                    for (var doc : database.list(EVENTS,100000)) {
                        var record = mapper.readTree(doc.getJson());
                        if (plan.remove(record.path("appName").asText(null),record.path("storyInstanceId").asText(null)))
                            database.delete(EVENTS,doc.getId());
                    }
                    com.dlz.lens.admin.ingestion.PackedBatch.cleanup(database,plan);
                    return null;
                } catch (Exception ex) { throw new IllegalStateException("Failed to clean journal",ex); }
            });
        }
    }

    private void clearEvidence() {
        if(database.split()!=null) return; // The receiver clears both stores and its pending set together.
        database.transaction(
                () -> {
                    database.clear(EVENTS);
                    database.clear(TRACES);
                    database.clear("ingest-batches");
                    return null;
                });
    }

    public Map<String, Object> diagnostics() {
        Map<String, Object> result = new LinkedHashMap<>(database.diagnostics());
        result.put("mode",database.split()==null?"legacy":"split");
        result.put("enabled", true);
        result.put("writer", "admin-event-processor");
        result.put("maxRecords", maxRecords);
        result.put("maxTraces", maxTraces);
        result.put("retentionDays", retentionDays);
        result.put("writeFailures", failures.get());
        result.put("lastError", lastError);
        return result;
    }

    @Override
    public void close() {
        collector.stop();
        // Keep Spring's named data sources alive until the final catalog write and pool cleanup.
        if(database.split()!=null) {
            try { collector.getStoryEngine().close(); }
            catch(InterruptedException interrupted){ Thread.currentThread().interrupt(); }
            catch(Exception failure){ failed(failure); }
        }
    }

    private void closeDatabaseAfterDrain() {
        collector.removeListener(events);
        collector.removeTraceFinalizationListener(traces);
        collector.removeClearListener(clear);
        collector.setStorageDiagnostics(null);
        database.close();
    }
}
