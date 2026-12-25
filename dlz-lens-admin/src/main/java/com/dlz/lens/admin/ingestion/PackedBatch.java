package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 紧凑批次数据：负责接收批次的解码与行准备。
 *
 * <p>兼容旧版 gzip JSON 批次，也支持性能模式下把紧凑事实行直接交给 SQL 写入器；包含字典字段去重、Row 行模型、准备与清理逻辑。</p>
 */
public final class PackedBatch {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] FIELDS = {"callStack", "sourceAnchors","caller","mapperLocation"};
    public static List<String> dictionaryFields(){return List.of(FIELDS);}
    public record Row(String id,String story,String payload,Map<String,String> refs) {}
    public record Prepared(EventBatch header, int count, String payload, Map<String,String> dictionary,
                           List<Row> rows,String fingerprint) {}

    static final class Builder {
        private final EventBatch header;
        private final Map<String,String> dictionary = new LinkedHashMap<>();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final GZIPOutputStream zip;
        private final List<Row> rows;
        private final MessageDigest content;
        private final byte[] scope;
        private final MessageDigest sha;
        private int count;

        Builder(EventBatch header) throws IOException { this(header,false); }

        Builder(EventBatch header,boolean split) throws IOException {
            EventIngestionService.validate(header);
            this.header=header;
            rows=split?new ArrayList<>():null;
            zip=split?null:new GZIPOutputStream(buffer);
            try {sha=MessageDigest.getInstance("SHA-256"); content=MessageDigest.getInstance("SHA-256");}
            catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
            var identity=header.getBuildIdentity();
            scope=JSON.writeValueAsBytes(split
                    ?List.of(identity.getAppName(),identity.getBuildId(),"structured-stack-v1","json-v1")
                    :List.of(identity.getAppName(),identity.getBuildId()));
            if(split) fingerprint('H',JSON.valueToTree(header));
            else write(JSON.valueToTree(header));
        }

        private void fingerprint(char kind, JsonNode value) throws IOException {
            content.update((byte)kind);
            content.update(JSON.writeValueAsBytes(value));
            content.update((byte)10);
        }

        private void write(JsonNode node) throws IOException {
            zip.write(JSON.writeValueAsBytes(node));
            zip.write(10);
        }

        void event(EventRecord event) throws IOException {
            if(event==null || !EventIngestionService.text(event.getId()))throw new IOException("Invalid event");
            ObjectNode node=JSON.valueToTree(event);
            if(rows!=null) fingerprint('E',node);
            var refs=new LinkedHashMap<String,String>();
            for(String field:rows==null?new String[]{"callStack","sourceAnchors"}:FIELDS){
                JsonNode body=node.get(field);
                if(body==null || body.isNull() || body.isEmpty())continue;
                byte[] bytes=JSON.writeValueAsBytes(body);
                sha.update(scope);
                sha.update(field.getBytes(StandardCharsets.UTF_8));
                String id=HexFormat.of().formatHex(sha.digest(bytes));
                String value=new String(bytes,StandardCharsets.UTF_8);
                String prior=dictionary.putIfAbsent(id,value);
                if(prior!=null && !prior.equals(value))throw new IOException("Dictionary collision");
                if(rows==null) node.put(field,id);
                else {
                    refs.put(field,id);
                    node.remove(field);
                }
            }
            if(rows!=null) {
                var fields=node.fields();
                while(fields.hasNext()) {
                    var field=fields.next();
                    if(field.getValue().isNull() && !"threadName".equals(field.getKey())) fields.remove();
                }
                rows.add(new Row(event.getId(),event.getStoryInstanceId(),JSON.writeValueAsString(node),refs));
            } else {
                zip.write('E');
                write(node);
            }
            count++;
        }

        void completion(TraceCompletion completion) throws IOException {
            if(completion==null || !EventIngestionService.text(completion.getStoryInstanceId()))
                throw new IOException("Invalid completion");
            if(rows!=null) {
                fingerprint('C',JSON.valueToTree(completion));
                rows.add(new Row(null,completion.getStoryInstanceId(),JSON.writeValueAsString(completion),Map.of()));
            } else {
                zip.write('C');
                write(JSON.valueToTree(completion));
            }
            count++;
        }

        Prepared finish() throws IOException {
            if(rows!=null) return new Prepared(header,count,"",dictionary,rows,HexFormat.of().formatHex(content.digest()));
            zip.close();
            String data="{\"lensPacked1\":\""+Base64.getEncoder().encodeToString(buffer.toByteArray())+"\"}";
            return new Prepared(header,count,data,dictionary,List.of(),null);
        }
    }

    static Prepared prepare(EventBatch batch) throws IOException { return prepare(batch,false); }
    static Prepared prepare(EventBatch batch,boolean split) throws IOException {
        EventIngestionService.validate(batch);
        EventBatch header=new EventBatch();
        header.setInstanceId(batch.getInstanceId());
        header.setBuildIdentity(batch.getBuildIdentity());
        header.setAppName(batch.getAppName());
        header.setIntegrations(batch.getIntegrations());
        header.setBootId(batch.getBootId());
        header.setBatchSequence(batch.getBatchSequence());
        header.setStatusObservedAt(batch.getStatusObservedAt());
        var builder=new Builder(header,split);
        for(var event:batch.getEvents())builder.event(event);
        for(var completion:batch.getCompletions())builder.completion(completion);
        return builder.finish();
    }

    public static void cleanup(EvidenceDatabase database, com.dlz.lens.admin.storage.RunCleanup plan) throws IOException {
        boolean packed = false;
        for (String key : database.journalKeys(100000)) {
            String json = database.get("ingest-batches",key);
            EventBatch batch = decode(json,database);
            String app = batch.getBuildIdentity().getAppName();
            if (!plan.includes(app)) continue;
            boolean modified = batch.getEvents().removeIf(e->plan.remove(app,e.getStoryInstanceId()));
            modified |= batch.getCompletions().removeIf(c->plan.remove(app,c.getStoryInstanceId()));
            if (!modified) continue;
            boolean compressed = json.startsWith("{\"lensPacked1\":");
            packed |= compressed;
            String payload = batch.getCompletions().isEmpty() && batch.getEvents().isEmpty()
                    ? null : compressed ? prepare(batch).payload() : JSON.writeValueAsString(batch);
            database.replaceJournalPayload(key,payload);
        }
        if (packed) database.pruneDictionary();
    }

    static EventBatch decode(String json,EvidenceDatabase database) throws IOException {
        if (!json.startsWith("{\"lensPacked1\":")) return JSON.readValue(json, EventBatch.class);
        Map<String,JsonNode> resolved=new HashMap<>();
        try(var input=new BufferedReader(new InputStreamReader(new GZIPInputStream(
                new ByteArrayInputStream(JSON.readTree(json).get("lensPacked1").binaryValue())),StandardCharsets.UTF_8))){
            EventBatch batch=JSON.readValue(input.readLine(),EventBatch.class);
            for(String line;(line=input.readLine())!=null;){
                if(line.startsWith("C")){
                    batch.getCompletions().add(JSON.readValue(line.substring(1),TraceCompletion.class));
                    continue;
                }
                if(!line.startsWith("E"))throw new IOException("Invalid fact");
                ObjectNode event=(ObjectNode)JSON.readTree(line.substring(1));
                for(String field:FIELDS){
                    if(!event.path(field).isTextual())continue;
                    String id=event.get(field).textValue();
                    JsonNode value=resolved.get(id);
                    if(value==null){
                        String text=database.get("ingest-dict",id);
                        if(text==null)throw new IOException("Missing dictionary entry");
                        resolved.put(id,value=JSON.readTree(text));
                    }
                    event.set(field,value);
                }
                batch.getEvents().add(JSON.treeToValue(event,EventRecord.class));
            }
            return batch;
        }
    }
}
