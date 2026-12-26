package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.admin.persistence.SplitJournal;
import com.dlz.lens.admin.workspace.ClientStatusStore;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * 事件接收服务：负责接收批次的持久化与确认，确认独立于索引/分析是否成功。
 *
 * <p>设计思路：</p>
 * <ul>
 * <li>先校验协议版本、身份字段、事件/完成 ID、批次计数与内容指纹，重复批次按内容一致性幂等处理；</li>
 * <li>在明细库同一事务内持久化事件、回执与处理任务，事务提交后才返回持久确认（durable=true）；</li>
 * <li>索引投影、故事分析与保留清理由后台线程/任务异步执行，未完成任务可在重启后继续；</li>
 * <li>维护心跳/诊断信息与保留策略（批次、回执、字典裁剪）。</li>
 * </ul>
 */
@Slf4j
public final class EventIngestionService {
    private final AdminEventProcessor collector;
    private final boolean compact;
    private final java.util.concurrent.ScheduledExecutorService projector;
    private volatile int untilMaintenance;
    private long maintenanceDue=System.currentTimeMillis()+60000;
    private void maintain(){
        if(database.split()!=null) {
            database.split().maintain();
            untilMaintenance=0;
            maintenanceDue=System.currentTimeMillis()+60000;
            return;
        }
        database.retain("ingest-batches",maxBatches,retentionDays);
        database.retain("ingest-receipts",100000,retentionDays);
        if(compact)database.pruneDictionary();
        untilMaintenance=0;
    }
    boolean split(){return database.split()!=null;}
    public boolean compact() { return compact; }

    @jakarta.annotation.PreDestroy
    public void shutdownProjection() {
        if (projector != null) {
            projector.shutdown();
            try { projector.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); }
            catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        }
    }

    private void project() {
        synchronized (collector) {
            try {
                retryPending(4);
                if(database.split()!=null) {
                    if(System.currentTimeMillis()>=maintenanceDue || untilMaintenance>=256) {
                        maintenanceDue=System.currentTimeMillis()+60000;
                        untilMaintenance=0;
                        maintain();
                    }
                } else if(pending.isEmpty() && untilMaintenance>=64){
                    synchronized(this){
                        if(pending.isEmpty() && untilMaintenance>=64)maintain();
                    }
                }
            }
            catch (Exception failure) { lastIndexError = failure.getClass().getSimpleName(); }
        }
    }
    private final EvidenceDatabase database;
    private final int maxBatches, retentionDays;
    private final ObjectMapper mapper = new ObjectMapper();
    @Getter private volatile com.dlz.lens.admin.workspace.ClientPolicies policies;
    public void configurePolicies(long slowMs) {
        policies=new com.dlz.lens.admin.workspace.ClientPolicies(database,slowMs);
    }
    EventBatch enforce(EventBatch batch) {
        var current=policies;
        if(current!=null && batch!=null && batch.getEvents()!=null && current.block(batch))
            batch.getEvents().stream().filter(java.util.Objects::nonNull)
                    .forEach(com.dlz.lens.protocol.transport.ParameterPolicy::strip);
        return batch;
    }
    @Getter private final ClientStatusStore clientStatuses = new ClientStatusStore();
    private final Set<String> pending = Collections.synchronizedSet(new LinkedHashSet<>());
    private volatile long indexFailures;
    private volatile int pendingCount;
    private volatile String lastIndexError;
    private final Map<String, Boolean> applied =
            new LinkedHashMap<String, Boolean>() {
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> entry) {
                    return size() > 10000;
                }
            };

    public EventIngestionService(
            AdminEventProcessor collector,
            EvidenceDatabase database,
            int maxBatches,
            int retentionDays) {
        this(collector,database,maxBatches,retentionDays,false);
    }

    public EventIngestionService(AdminEventProcessor collector, EvidenceDatabase database,
                                 int maxBatches, int retentionDays, boolean compact) {
        this.compact = compact;
        this.projector = compact ? java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r,"lens-project"); t.setDaemon(true); return t;
        }) : null;
        if (maxBatches < 1 || retentionDays < 1)
            throw new IllegalArgumentException("Positive journal bounds required");
        this.collector = collector;
        this.database = database;
        this.maxBatches = Math.min(10000, maxBatches);
        this.retentionDays = retentionDays;
        collector.setIngestionDiagnostics(this::getDiagnostics);
        // The projector already holds the collector lock. Block compact ACKs until cleanup commits.
        collector.setCleanupGate(action -> {
            synchronized (compact ? this : collector) {
                try { retryPending(pending.size()); }
                catch (java.io.IOException error) { throw new IllegalStateException("Cannot finish projection",error); }
                if (!pending.isEmpty()) throw new IllegalStateException("Pending projections");
                action.run();
            }
        });
        if (compact) {
            if(database.split()!=null) {
                pending.addAll(database.split().recoveryKeys(Math.min(maxBatches,500)));
                pendingCount=pending.size();
                collector.addClearListener(()->{
                    synchronized(this){
                        database.split().clear();
                        pending.clear();
                        pendingCount=0;
                    }
                });
                projector.scheduleWithFixedDelay(this::project,0,25,java.util.concurrent.TimeUnit.MILLISECONDS);
                return;
            }
            database.initializeDictionary();
            collector.addClearListener(database::pruneDictionary);
            List<String> keys = database.journalKeys(this.maxBatches);
            Collections.reverse(keys);
            pending.addAll(keys);
            pendingCount = pending.size();
            projector.scheduleWithFixedDelay(this::project, 0, 25, java.util.concurrent.TimeUnit.MILLISECONDS);
            return;
        }
        List<EvidenceDatabase.Document> documents =
                database.list("ingest-batches", this.maxBatches);
        Collections.reverse(documents);
        try {
            var restored = collector.getStorage().restoredWindow();
            var catalog = collector.getStoryEngine().getCatalog();
            int skipped = 0;
            for (EvidenceDatabase.Document document : documents) {
                String key = document.getId();
                EventBatch batch = PackedBatch.decode(document.getJson(),database);
                // The catalog checkpoint alone does not prove the query indexes survived.
                if (catalog.hasAcceptedBatch(key) && restored.test(batch)) {
                    applied.put(key, true);
                    skipped++;
                } else {
                    process(key, batch);
                }
            }
            log.info(
                    "Lens journal recovery: {} retained, {} skipped, {} replayed, {} pending",
                    documents.size(), skipped, documents.size() - skipped, pendingCount);

        } catch (java.io.IOException corrupt) {
            throw new IllegalStateException("Cannot read accepted facts", corrupt);
        }
    }

    public Map<String, Object> getDiagnostics() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pendingBatches", pendingCount);
        result.put("indexFailures", indexFailures);
        result.put("lastIndexError", lastIndexError);
        return result;
    }

/**
 * 接收并验证一个上报批次：身份/版本/计数/指纹校验通过后持久化并返回确认；失败时返回拒绝计数或抛出可映射的接收异常。确认只代表持久化成功，不保证索引分析已完成。
 */
    public EventAcknowledgement accept(EventBatch batch) {
        enforce(batch);
        try { return acceptPrepared(batch, compact ? PackedBatch.prepare(batch,split()) : null); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    private static String batchKey(EventBatch batch) {
        return hash(identityPart(batch.getBuildIdentity().getAppName())+identityPart(batch.getInstanceId())
                +identityPart(batch.getBootId())+batch.getBatchSequence());
    }

    SplitJournal.Plan plan(PackedBatch.Prepared packed) throws java.io.IOException {
        return database.split()==null || packed==null || packed.count()==0 ? null
                : SplitJournal.prepare(batchKey(packed.header()),packed);
    }

    EventAcknowledgement acceptPrepared(EventBatch batch, PackedBatch.Prepared prepared) throws java.io.IOException {
        return acceptPrepared(batch,prepared,plan(prepared));
    }

    synchronized EventAcknowledgement acceptPrepared(EventBatch batch, PackedBatch.Prepared prepared, SplitJournal.Plan plan) {
        synchronized (compact ? this : collector) {
            validate(batch);
            try {
                // Heartbeats also retry a bounded amount of unfinished indexing, without another
                // worker.
                if (!compact) retryPending(5);
                EventAcknowledgement ack = new EventAcknowledgement();
                ack.setBootId(batch.getBootId());
                ack.setBatchSequence(batch.getBatchSequence());
                clientStatuses.accept(batch);
                int count = compact ? prepared.count() : batch.getEvents().size() + batch.getCompletions().size();
                if (count == 0) {
                    ack.setDurable(false);
                    return ack;
                }
                if (compact && pending.size() >= maxBatches)
                    throw new IllegalStateException("Projection queue full");
                if(database.split()!=null) {
                    var committed=database.split().append(plan);
                    if(committed.ack().getAcceptedCount()>0) pending.add(Long.toString(committed.batchId()));
                    pendingCount=pending.size();
                    untilMaintenance++;
                    return committed.ack();
                }
                String key = batchKey(batch);
                boolean fresh =
                        database.acceptBatch(
                                key, compact ? prepared.payload() : mapper.writeValueAsString(batch), System.currentTimeMillis(),
                                compact ? prepared.dictionary() : Collections.emptyMap());
                ack.setDurable(true);
                // Surviving receipts acknowledge cleared batches without resurrecting their facts.
                if (compact) {
                    if (fresh) pending.add(key);
                    pendingCount = pending.size();
                } else if (!applied.containsKey(key) && database.get("ingest-batches", key) != null)
                    process(key, batch);
                if (fresh) ack.setAcceptedCount(count);
                else ack.setDuplicateCount(count);
                if(compact)untilMaintenance++;
                else maintain();
                return ack;
            } catch (RuntimeException failure) {
                throw failure;
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Cannot persist accepted facts", failure);
            }
        }
    }

    private void retryPending(int limit) throws java.io.IOException {
        List<String> retry = new ArrayList<>(limit);
        synchronized (pending) {
            for (String key : pending) {
                retry.add(key);
                if (retry.size() >= limit) break;
            }
        }
        for (String key : retry.subList(0, Math.min(limit, retry.size()))) {
            if (!compact) pending.remove(key);
            if(database.split()!=null) {
                try {
                    var batch=database.split().load(key);
                    if(batch==null) pending.remove(key);
                    else process(key,batch);
                } catch(Exception failure) {
                    indexFailures++;
                    lastIndexError=failure.getClass().getSimpleName();
                    pending.remove(key);
                    pending.add(key);
                }
                continue;
            }
            String json = database.get("ingest-batches", key);
            if (json != null) {
                try { process(key, PackedBatch.decode(json,database)); }
                catch (java.io.IOException error) { pending.remove(key); pending.add(key); throw error; }
            } else pending.remove(key);
            pendingCount=pending.size();
        }
        pendingCount = pending.size();
    }

    private void process(String key, EventBatch batch) {
        try {
            collector.getStoryEngine().applyAcceptedBatch(key, () -> apply(batch));
            if(database.split()!=null) database.split().projected(key,batch,collector.getStorage());
            applied.put(key, true);
            pending.remove(key);
        } catch (RuntimeException failure) {
            pending.remove(key);
            // Facts are already durable; an analysis bug must not block a delivery ACK.
            pending.add(key);
            if (!compact && pending.size() > maxBatches) pending.remove(pending.iterator().next());
            indexFailures++;
            lastIndexError = failure.getClass().getSimpleName();
        }
        pendingCount = pending.size();
        if (pendingCount == 0) lastIndexError = null;
    }

    private void apply(EventBatch batch) {
        List<SqlRecord> records = new ArrayList<>(batch.getEvents().size());
        for (EventRecord fact : batch.getEvents()) {
            SqlRecord record = mapper.convertValue(fact, SqlRecord.class);
            record.setAppName(batch.getBuildIdentity().getAppName());
            record.setBuildId(batch.getBuildIdentity().getBuildId());
            record.setInstanceId(batch.getInstanceId());
            records.add(record);
        }
        collector.collectBatch(records);
        for (TraceCompletion completion : batch.getCompletions())
            collector.completeTrace(completion, batch.getBuildIdentity(), batch.getInstanceId());
    }

    static void validate(EventBatch b) {
        if (b == null
                || b.getSchemaVersion() != EventBatch.SCHEMA_VERSION
                || b.getBuildIdentity() == null
                || !text(b.getBuildIdentity().getAppName())
                || !text(b.getBuildIdentity().getBuildId())
                || !text(b.getBootId())
                || !text(b.getInstanceId())
                || b.getBatchSequence() < 1
                || b.getEvents().size() + b.getCompletions().size() > 1000)
            throw new IllegalArgumentException("Invalid event envelope");
        for (EventRecord e : b.getEvents())
            if (e == null || !text(e.getId())) throw new IllegalArgumentException("Invalid event");
        for (TraceCompletion c : b.getCompletions())
            if (c == null || !text(c.getStoryInstanceId()))
                throw new IllegalArgumentException("Invalid completion");
    }

    static boolean text(String s) {
        return s != null && !s.trim().isEmpty() && s.length() <= 256;
    }

    private static String identityPart(String value) {
        return value.length() + ":" + value;
    }

    private static String hash(String key) {
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes) out.append(String.format("%02x", b));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
