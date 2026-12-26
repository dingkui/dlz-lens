package com.dlz.lens.admin.persistence;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.PackedBatch;
import com.dlz.lens.admin.storage.InMemoryStorage;
import com.dlz.lens.admin.workspace.TraceSearchService;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.dlz.lens.admin.persistence.LensEventStore.*;

/**
 * 双库 SQLite 日志：明细库保存事实、回执、字典与投影任务，主库保存执行投影与故事；只以明细库事务提交作为 Agent 确认依据。
 *
 * <p>实现要点：</p>
 * <ul>
 * <li>初始化索引、字典表（含引用计数触发器自动回收）、投影工作表与批次工作表；</li>
 * <li>接收时原子写入批次、回执与待处理任务；</li>
 * <li>后台按修订号幂等投影到主库，旧修订不覆盖新修订；</li>
 * <li>保留到期清理时级联释放字典与任务，支持容量/天数阈值与诊断统计。</li>
 * </ul>
 */
public final class SplitJournal implements AutoCloseable {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final LensStorePair pair;
    private final LensSqliteStore detail;
    final LensSqliteStore main;
    private final long retention,capacity;
    private volatile long used;
    private long writes;
    private final int warmLimit;

    SplitJournal(LensAdminProperties.StorageProperties config) throws IOException {
        this(config, 2000);
    }
    SplitJournal(LensAdminProperties.StorageProperties config,int maxTraces) throws IOException {
        var settings=config.getEvents();
        warmLimit=config.getMaxTraces()==null?maxTraces:config.getMaxTraces();
        retention=settings.getRetentionDays()*86400000L;
        capacity=settings.capacity();
        pair=new LensStorePair(Path.of(config.getMain().getPath()),Path.of(settings.getPath()),settings.getReaderThreads());
        detail=pair.events.db;
        main=pair.metadata.db;
        try {
            detail.write(j->{
                j.execute("create index if not exists lens_fact_batch on lens_fact(batch_id,seq)");
                j.execute("create index if not exists lens_receipt_time on lens_ingest_receipt(accepted_at)");
                j.execute("create table if not exists lens_dictionary(id integer primary key autoincrement, hash_id blob unique not null, payload text not null)");
                j.execute("""
                        create table if not exists lens_dict_ref(
                        batch_id integer not null references lens_ingest_receipt(id),
                        dict_id integer not null references lens_dictionary(id),
                        primary key(batch_id,dict_id)) without rowid
                        """);
                j.execute("create index if not exists lens_ref_dict on lens_dict_ref(dict_id)");
                // Only check IDs touched by retention, not the entire dictionary and work tables.
                j.execute("""
                        create trigger if not exists lens_release_dict after delete on lens_dict_ref begin
                        delete from lens_dictionary where id=old.dict_id
                          and not exists(select 1 from lens_dict_ref where dict_id=old.dict_id);
                        end
                        """);
                j.execute("""
                        create trigger if not exists lens_release_execution after delete on lens_fact
                        when old.execution_id is not null begin
                        delete from lens_projection_work where execution_id=old.execution_id and applied>=target
                          and not exists(select 1 from lens_fact where execution_id=old.execution_id);
                        end
                        """);
                j.execute("create table if not exists lens_batch_work(batch_id integer primary key references lens_ingest_receipt(id), done integer not null default 0)");
                j.execute("create index if not exists lens_work_target on lens_projection_work(target)");
                j.execute("create index if not exists lens_batch_pending on lens_batch_work(done)");
                j.execute("create table if not exists lens_clear_intent(id integer primary key)");
                j.execute("create table if not exists lens_cleanup_removed(kind integer, id integer, primary key(kind,id)) without rowid");
                used=usage(j);
                return null;
            });
            main.write(j->j.update("create table if not exists lens_applied_batch(batch_id integer primary key, applied_at integer not null)"));
            if(detail.read(j->j.queryForObject("select count(*) from lens_clear_intent",Integer.class))>0) clear();
            finishCleanup();
        } catch(RuntimeException e) {pair.close(); throw e;}
    }

    private static long usage(JdbcTemplate j) {
        return (j.queryForObject("pragma page_count",Long.class)-j.queryForObject("pragma freelist_count",Long.class))
                *j.queryForObject("pragma page_size",Long.class);
    }

    public record Plan(Delivery delivery,Map<String,String> dictionary,int bytes) {}

    /** Parse the compact wire representation on a compute thread, never expand dictionary values here. */
    public static Plan prepare(String key,PackedBatch.Prepared packed) throws IOException {
        var b=packed.header();
        String scope=part(b.getBuildIdentity().getAppName())+part(b.getInstanceId())+part(b.getBootId());
        var facts=new ArrayList<Fact>(packed.count());
        String header=JSON.writeValueAsString(b);
        int bytes=header.length()*2;
        for(var row:packed.rows()) {
            boolean event=row.id()!=null;
            String id=event?digest(scope+"E"+row.id()):digest(scope+"C"+row.payload());
            facts.add(new Fact(id,execution(scope,row.story()),event?"EVENT":"COMPLETION",row.payload(),row.refs()));
            bytes=Math.addExact(bytes,row.payload().length()*2+256);
        }
        if(facts.size()!=packed.count()) throw new IOException("Incomplete delivery");
        var delivery=new Delivery(key,packed.fingerprint(),header,b.getBootId(),b.getBatchSequence(),facts);
        return new Plan(delivery,packed.dictionary(),bytes);
    }

    public record Commit(long batchId, EventAcknowledgement ack) {}

    public synchronized Commit append(Plan plan) {
        Delivery d=plan.delivery;
        try {
            return detail.write(j->{
                if((writes++ & 15)==0 || used>=capacity) used=usage(j);
                if(used>=capacity && j.queryForObject("select count(*) from lens_ingest_receipt where batch_key=?",
                        Integer.class,binary(d.key()))==0) throw new IllegalStateException("Lens detail capacity reached");
                var commit=pair.events.append(j,d,plan.dictionary());
                if(commit.ack().getAcceptedCount()>0)
                    j.update("insert into lens_batch_work(batch_id) values(?)",commit.batchId());
                return commit;
            });
        } catch(RuntimeException error) {
            for(Throwable cause=error;cause!=null;cause=cause.getCause()) {
                if(cause instanceof IllegalArgumentException ||
                        cause instanceof java.sql.SQLException && cause.getMessage()!=null &&
                                cause.getMessage().contains("conflicting fact identity"))
                    throw new IllegalArgumentException("Conflicting delivery",error);
            }
            throw error;
        }
    }

    /** Warm recent query views and always include unconfirmed work, even outside the warm window. */
    public List<String> recoveryKeys(int window) {
        return detail.read(j->j.queryForList("""
                with recent as (select execution_id from lens_projection_work order by target desc limit ?),
                to_load as (
                  select batch_id from lens_batch_work where done=0
                  union select batch_id from (select batch_id from lens_batch_work order by rowid desc limit ?)
                  union select f.batch_id from recent r join lens_fact f on f.execution_id=r.execution_id
                )
                select w.batch_id from to_load t join lens_batch_work w on w.batch_id=t.batch_id order by w.rowid
                """,String.class,warmLimit,window));
    }

    private record BatchData(String header,Map<Long,String> dict,List<String> rows) {}

    public EventBatch load(String key) throws IOException {
        long batchId=Long.parseLong(key);
        BatchData data=detail.read(j->{
            var headers=j.queryForList("select header from lens_ingest_receipt where id=?",String.class,batchId);
            if(headers.isEmpty()) return null;
            Map<Long,String> dict=new HashMap<>();
            j.query("select d.id,d.payload from lens_dict_ref r join lens_dictionary d on r.dict_id=d.id where r.batch_id=?",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs->dict.put(rs.getLong(1),rs.getString(2)),batchId);
            return new BatchData(headers.get(0),dict,j.queryForList(
                    "select (case kind when 1 then 'E' else 'C' end)||payload from lens_fact where batch_id=? order by seq",String.class,batchId));
        });
        if(data==null || data.rows.isEmpty()) return null;
        EventBatch batch=JSON.readValue(data.header,EventBatch.class);
        Map<Long,JsonNode> resolved=new HashMap<>();
        for(String row:data.rows) {
            if(row.charAt(0)=='C') {
                batch.getCompletions().add(JSON.readValue(row.substring(1),TraceCompletion.class));
                continue;
            }
            ObjectNode node=(ObjectNode)JSON.readTree(row.substring(1));
            for(String field:PackedBatch.dictionaryFields()) {
                if(!node.path(field).isIntegralNumber()) continue;
                long id=node.get(field).longValue();
                String body=data.dict.get(id);
                if(body==null) throw new IOException("Missing dictionary reference");
                if(!resolved.containsKey(id)) resolved.put(id,JSON.readTree(body));
                node.set(field,resolved.get(id));
            }
            batch.getEvents().add(JSON.treeToValue(node,EventRecord.class));
        }
        return batch;
    }

    private record Change(long execution,String hash,long revision,int count) {}
    public void projected(String key,EventBatch batch,InMemoryStorage storage) {
        long batchId=Long.parseLong(key);
        boolean done=detail.read(j->j.queryForObject("select done from lens_batch_work where batch_id=?",Integer.class,batchId)==1);
        if(done) return;
        String scope=part(batch.getBuildIdentity().getAppName())+part(batch.getInstanceId())+part(batch.getBootId());
        Map<String,String> ids=new HashMap<>();
        batch.getEvents().forEach(e->ids.put(execution(scope,e.getStoryInstanceId()),e.getStoryInstanceId()));
        batch.getCompletions().forEach(c->ids.put(execution(scope,c.getStoryInstanceId()),c.getStoryInstanceId()));
        var changes=detail.read(j->j.query("""
                select execution_id,lower(hex(hash_id)),max(seq),sum(kind=1)
                from lens_fact join lens_projection_work using(execution_id)
                where batch_id=? and execution_id is not null group by execution_id
                """,(rs,n)->new Change(rs.getLong(1),rs.getString(2),rs.getLong(3),rs.getInt(4)),batchId));
        main.write(j->{
            // This independent checkpoint closes the crash window between the two commits.
            if(j.update("insert or ignore into lens_applied_batch values(?,?)",batchId,System.currentTimeMillis())==0)
                return null;
            for(var c:changes) {
                var trace=storage.getTrace(ids.get(c.hash));
                String summary=null;
                if(trace!=null) try { summary=JSON.writeValueAsString(TraceSearchService.summary(trace)); }
                catch(IOException failure){throw new IllegalStateException(failure);}
                j.update("""
                        insert into lens_execution(execution_id,revision,event_count,completion,hash_id) values(?,?,?,?,?)
                        on conflict(hash_id) do update set execution_id=excluded.execution_id,
                        revision=max(lens_execution.revision,excluded.revision),
                        event_count=lens_execution.event_count+excluded.event_count,
                        completion=coalesce(excluded.completion,lens_execution.completion)

                        """,c.execution,c.revision,c.count,summary,binary(c.hash));
            }
            return null;
        });
        synchronized(this) {
            detail.write(j->{
                for(var c:changes) j.update("update lens_projection_work set applied=max(applied,?) where execution_id=?",
                        c.revision,c.execution);
                return j.update("update lens_batch_work set done=1 where batch_id=?",batchId);
            });
        }
    }

    public synchronized void maintain() {
        detail.write(j->{
            long now=System.currentTimeMillis();
            used=usage(j);
            var keys=j.queryForList("""
                    select r.id from lens_ingest_receipt r join lens_batch_work w on r.id=w.batch_id
                    where w.done=1 and r.accepted_at<? order by r.accepted_at limit 64
                    """,Long.class,used>=capacity-capacity/10?now:now-retention);
            for(long key:keys) {
                j.update("delete from lens_dict_ref where batch_id=?",key);
                j.update("delete from lens_fact where batch_id=?",key);
                j.update("delete from lens_batch_work where batch_id=?",key);
                j.update("update lens_ingest_receipt set header='' where id=?",key);
            }
            j.update("delete from lens_ingest_receipt where accepted_at<? and not exists(select 1 from lens_batch_work where batch_id=lens_ingest_receipt.id)",
                    now-Math.max(retention,90L*86400000));
            return null;
        });
    }

    private record Completion(String app, String id, String owner, String method) {}

    /** Filter individual executions, including batches shared by kept and removed cases. */
    public synchronized void cleanup(com.dlz.lens.admin.storage.RunCleanup plan) {
        finishCleanup();
        var cases = new HashMap<Long,Completion>();
        if (!plan.deleteEntries) {
            detail.read(j -> {
                j.query("""
                    select f.execution_id,json_extract(r.header,'$.buildIdentity.appName'),
                           json_extract(f.payload,'$.storyInstanceId'),json_extract(f.payload,'$.entryClassName'),
                           json_extract(f.payload,'$.entryMethodName')
                    from lens_fact f join lens_ingest_receipt r on r.id=f.batch_id where f.kind=2
                    """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    if (plan.includes(rs.getString(2))) cases.put(rs.getLong(1),
                            new Completion(rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5)));
                });
                return null;
            });
            main.read(j -> {
                j.query("select execution_id,completion from lens_execution where completion is not null",
                        (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    var row = cases.get(rs.getLong(1));
                    if (row == null) return;
                    try {
                        var summary = JSON.readTree(rs.getString(2));
                        String type = summary.path("storyTypeId").asText(null);
                        String path = summary.path("pathId").asText(null);
                        if (type == null && path != null) {
                            var t = JSON.readerFor(com.dlz.lens.admin.model.RequestTrace.class)
                                    .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                                    .<com.dlz.lens.admin.model.RequestTrace>readValue(summary);
                            t.setEntryClassName(row.owner);
                            t.setEntryMethodName(row.method);
                            type = com.dlz.lens.admin.analysis.StoryCompiler.storedType(t,path);
                        }
                        plan.consider(row.app,type,row.id,summary.path("startTime").asLong());
                    } catch (IOException ex) { throw new IllegalStateException("Invalid execution summary",ex); }
                });
                return null;
            });
        }
        var keep = cases.entrySet().stream().filter(e->!plan.remove(e.getValue().app,e.getValue().id))
                .map(Map.Entry::getKey).toList();
        detail.write(j -> {
            j.execute("create temp table if not exists cleanup_scope(id integer primary key)");
            j.execute("create temp table if not exists cleanup_keep(id integer primary key)");
            j.update("delete from cleanup_scope");
            j.update("delete from cleanup_keep");
            if (!keep.isEmpty()) j.batchUpdate("insert into cleanup_keep values(?)",keep,500,(p,id)->p.setLong(1,id));
            j.update("""
                insert into cleanup_scope select r.id from lens_ingest_receipt r join lens_batch_work w on w.batch_id=r.id
                where w.done=1 and (? is null or json_extract(r.header,'$.buildIdentity.appName')=?)
                """,plan.app,plan.app);
            if(plan.selective()) {
                // All unselected executions, including unfinished ones in a shared batch, must survive.
                var selected=cases.entrySet().stream().filter(e->plan.remove(e.getValue().app,e.getValue().id))
                        .map(Map.Entry::getKey).toList();
                j.execute("create temp table if not exists cleanup_selected(id integer primary key)");
                j.update("delete from cleanup_selected");
                if(!selected.isEmpty()) j.batchUpdate("insert into cleanup_selected values(?)",selected,500,(p,id)->p.setLong(1,id));
                j.update("insert or ignore into cleanup_keep select distinct execution_id from lens_fact where execution_id is not null and execution_id not in cleanup_selected");
                j.update("delete from cleanup_scope where id not in (select batch_id from lens_fact where execution_id in cleanup_selected)");
            }
            j.update("""
                insert or ignore into lens_cleanup_removed select 1,execution_id from lens_fact
                where batch_id in cleanup_scope and execution_id is not null and execution_id not in cleanup_keep
                """);
            j.update("""
                delete from lens_fact where batch_id in cleanup_scope
                and ((execution_id is null and ?=0) or (execution_id is not null and execution_id not in cleanup_keep))
                """,plan.selective()?1:0);
            // Removing the last reference releases its dictionary payload via lens_release_dict.
            String refs = String.join(",",PackedBatch.dictionaryFields().stream()
                    .map(field -> "json_extract(f.payload,'$."+field+"')").toList());
            j.update("delete from lens_dict_ref where batch_id in cleanup_scope and not exists "
                    +"(select 1 from lens_fact f where f.batch_id=lens_dict_ref.batch_id and f.kind=1 and dict_id in ("+refs+"))");
            j.update("delete from cleanup_scope where exists(select 1 from lens_fact f where f.batch_id=cleanup_scope.id)");
            j.update("insert into lens_cleanup_removed select 2,id from cleanup_scope");
            j.update("delete from lens_batch_work where batch_id in cleanup_scope");
            // Preserve lightweight receipts so a retried upload cannot restore deleted events.
            j.update("update lens_ingest_receipt set header='' where id in cleanup_scope");
            j.update("delete from cleanup_scope");
            j.update("delete from cleanup_keep");
            used=usage(j);
            return null;
        });
        finishCleanup();
    }

    /** Idempotent second commit, also resumed after an interrupted cleanup. */
    private void finishCleanup() {
        for (int kind : List.of(1,2)) {
            String sql = kind==1 ? "delete from lens_execution where execution_id=?" :
                    "delete from lens_applied_batch where batch_id=?";
            while (true) {
                var ids = detail.read(j->j.queryForList("select id from lens_cleanup_removed where kind=? limit 1000",Long.class,kind));
                if (ids.isEmpty()) break;
                main.write(j->j.batchUpdate(sql,ids,500,(p,id)->p.setLong(1,id)));
                detail.write(j->j.batchUpdate("delete from lens_cleanup_removed where kind=? and id=?",ids,500,
                        (p,id)->{p.setInt(1,kind);p.setLong(2,id);}));
            }
        }
    }

    public synchronized void clear() {
        detail.write(j->{
            j.update("insert or ignore into lens_clear_intent values(1)");
            for(String table:List.of("lens_fact","lens_projection_work","lens_batch_work","lens_dict_ref","lens_dictionary"))
                j.update("delete from "+table);
            return null;
        });
        main.write(j->{
            j.update("delete from lens_applied_batch");
            return j.update("delete from lens_execution");
        });
        detail.write(j->j.update("delete from lens_clear_intent"));
    }
    public void close(){pair.close();}
}
