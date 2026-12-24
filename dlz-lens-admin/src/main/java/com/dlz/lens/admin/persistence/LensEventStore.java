package com.dlz.lens.admin.persistence;

import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Split-mode journal. Input is an already validated, sanitized v2 delivery. */
final class LensEventStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    final LensSqliteStore db;

    LensEventStore(LensSqliteStore db) {
        this.db = db;
        db.write(j -> {
            j.execute("""
                    create table if not exists lens_ingest_receipt(
                    id integer primary key autoincrement, batch_key blob unique not null, digest blob not null, header text not null,
                    item_count integer not null, accepted_at integer not null)
                    """);
            j.execute("""
                    create table if not exists lens_fact(
                    seq integer primary key autoincrement, fact_key blob unique not null,
                    batch_id integer not null references lens_ingest_receipt(id),
                    execution_id integer references lens_projection_work(execution_id),
                    kind integer not null check(kind in (1,2)), payload text not null)
                    """);
            j.execute("create index if not exists lens_fact_execution on lens_fact(execution_id,seq)");
            j.execute("""
                    create trigger if not exists lens_conflict before insert on lens_fact
                    when exists(select 1 from lens_fact where fact_key=new.fact_key and payload<>new.payload)
                    begin select raise(abort,'conflicting fact identity'); end
                    """);
            j.execute("""
                    create table if not exists lens_projection_work(
                    execution_id integer primary key autoincrement, hash_id blob unique not null,
                    target integer not null default 0, applied integer not null default 0)
                    """);
            j.execute("create index if not exists lens_pending on lens_projection_work(target) where target>applied");
            j.execute("""
                    create trigger if not exists lens_schedule after insert on lens_fact
                    when new.execution_id is not null begin
                    update lens_projection_work set target=new.seq where execution_id=new.execution_id; end
                    """);
            return null;
        });
    }

    record Fact(String key, String execution, String kind, String payload, Map<String,String> refs) {}
    record Delivery(String key, String digest, String header, String boot, long sequence, List<Fact> facts) {}

    static Delivery prepare(EventBatch b) throws JsonProcessingException {
        String scope = part(b.getBuildIdentity().getAppName()) + part(b.getInstanceId()) + part(b.getBootId());
        String key = digest(scope + b.getBatchSequence());
        int count = b.getEvents().size() + b.getCompletions().size();
        if (count == 0 || count > 1000) throw new IllegalArgumentException("Expected 1..1000 facts");
        var facts = new ArrayList<Fact>(count);
        for (var e : b.getEvents()) {
            if (e.getId() == null || e.getId().isBlank()) throw new IllegalArgumentException("Missing event ID");
            facts.add(new Fact(digest(scope + "E" + e.getId()), execution(scope,e.getStoryInstanceId()),
                    "EVENT", JSON.writeValueAsString(e),Map.of()));
        }
        for (var c : b.getCompletions()) {
            String id = execution(scope,c.getStoryInstanceId());
            if (id == null) throw new IllegalArgumentException("Missing completion ID");
            String payload = JSON.writeValueAsString(c);
            facts.add(new Fact(digest(scope + "C" + payload), id, "COMPLETION", payload,Map.of()));
        }
        var header = JSON.<com.fasterxml.jackson.databind.node.ObjectNode>valueToTree(b);
        header.remove(List.of("events","completions"));
        return new Delivery(key, digest(JSON.writeValueAsString(b)), header.toString(), b.getBootId(),
                b.getBatchSequence(), List.copyOf(facts));
    }

    static String execution(String scope, String story) {
        return story == null || story.isBlank() ? null : digest(scope + part(story));
    }

    static String part(String s) {
        return s.length() + ":" + s;
    }

    static String digest(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    List<EventAcknowledgement> append(List<Delivery> deliveries) {
        // Transaction completion is the only point at which these ACKs may escape.
        return db.write(j -> deliveries.stream().map(d -> append(j,d,Map.of()).ack()).toList());
    }

    static byte[] binary(String hash) {
        return HexFormat.of().parseHex(hash);
    }

    private static long executionId(JdbcTemplate j, String hash) {
        var bytes = binary(hash);
        var existing = j.queryForList("select execution_id from lens_projection_work where hash_id=?",Long.class,bytes);
        if (!existing.isEmpty()) return existing.get(0);
        return j.queryForObject("insert into lens_projection_work(hash_id) values(?) returning execution_id",Long.class,bytes);
    }

    private static long dictionaryId(JdbcTemplate j, String hash, String payload) {
        var bytes = binary(hash);
        var existing = j.query("select id,payload=? from lens_dictionary where hash_id=?", (rs,n) -> {
            if (!rs.getBoolean(2)) throw new IllegalArgumentException("Dictionary identity conflict");
            return rs.getLong(1);
        },payload,bytes);
        if (!existing.isEmpty()) return existing.get(0);
        return j.queryForObject("insert into lens_dictionary(hash_id,payload) values(?,?) returning id",Long.class,bytes,payload);
    }

    // The pre-serialized event always contains an id. Only fixed field names and numeric IDs are appended.
    private static String payload(Fact fact, Map<String,Long> ids) {
        if (fact.refs().isEmpty()) return fact.payload();
        var text = new StringBuilder(fact.payload());
        text.setLength(text.length()-1);
        fact.refs().forEach((field,hash) -> text.append(",\"").append(field).append("\":")
                .append(Objects.requireNonNull(ids.get(hash))));
        return text.append('}').toString();
    }

    SplitJournal.Commit append(JdbcTemplate j, Delivery d, Map<String,String> dictionary) {
        int count = d.facts().size();
        byte[] key = binary(d.key()), fingerprint = binary(d.digest());
        var receipt = j.queryForList("""
                insert into lens_ingest_receipt(batch_key,digest,header,item_count,accepted_at) values(?,?,?,?,?)
                on conflict(batch_key) do nothing returning id
                """, Long.class,key,fingerprint,d.header(),count,System.currentTimeMillis());
        int accepted = 0;
        long batchId;
        if (receipt.isEmpty()) {
            batchId = j.queryForObject("select id,digest from lens_ingest_receipt where batch_key=?", (rs,n) -> {
                if (!Arrays.equals(fingerprint,rs.getBytes(2))) throw new IllegalArgumentException("Conflicting batch identity");
                return rs.getLong(1);
            },key);
        } else {
            batchId = receipt.get(0);
            var ids = new HashMap<String,Long>();
            dictionary.forEach((hash,value) -> ids.put(hash,dictionaryId(j,hash,value)));
            var executions = new HashMap<String,Long>();
            for (var f : d.facts()) if (f.execution()!=null)
                executions.computeIfAbsent(f.execution(),hash -> executionId(j,hash));
            int[][] changes = j.batchUpdate("""
                    insert into lens_fact(fact_key,batch_id,execution_id,kind,payload)
                    values(?,?,?,?,?) on conflict(fact_key) do nothing
                    """,d.facts(),count,(p,f) -> {
                p.setBytes(1,binary(f.key()));
                p.setLong(2,batchId);
                if (f.execution()==null) p.setNull(3,java.sql.Types.INTEGER);
                else p.setLong(3,executions.get(f.execution()));
                p.setInt(4,"EVENT".equals(f.kind()) ? 1 : 2);
                p.setString(5,payload(f,ids));
            });
            for (int[] group : changes) for (int change : group) {
                if (change < 0) throw new IllegalStateException("Unknown insert count");
                accepted += change;
            }
            if (accepted>0) for (long id : ids.values())
                j.update("insert into lens_dict_ref(batch_id,dict_id) values(?,?)",batchId,id);
        }
        var ack = new EventAcknowledgement();
        ack.setBootId(d.boot());
        ack.setBatchSequence(d.sequence());
        ack.setDurable(true);
        ack.setAcceptedCount(accepted);
        ack.setDuplicateCount(count-accepted);
        return new SplitJournal.Commit(batchId,ack);
    }

    record Work(long execution, long revision, String hash) {}
    List<Work> pending(int limit) {
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid work page");
        return db.read(j -> j.query("""
                select execution_id,target,lower(hex(hash_id)) from lens_projection_work
                where target>applied order by target limit ?
                """,(rs,n) -> new Work(rs.getLong(1),rs.getLong(2),rs.getString(3)),limit));
    }

    record Row(long sequence, String kind, String payload) {}
    List<Row> page(Work work, long after, int limit) {
        if (limit < 1 || limit > 200) throw new IllegalArgumentException("Invalid detail page");
        return db.read(j -> j.query("""
                select seq,kind,payload from lens_fact
                where execution_id=? and seq>? and seq<=? order by seq limit ?
                """,(rs,n) -> new Row(rs.getLong(1),rs.getInt(2)==1?"EVENT":"COMPLETION",rs.getString(3)),
                work.execution(),after,work.revision(),limit));
    }

    void finish(Work work) {
        db.write(j -> j.update("""
                update lens_projection_work set applied=? where execution_id=? and applied<? and target>=?
                """,work.revision(),work.execution(),work.revision(),work.revision()));
    }
}
