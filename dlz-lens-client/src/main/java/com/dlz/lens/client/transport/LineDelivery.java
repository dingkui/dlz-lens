package com.dlz.lens.client.transport;

import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * 性能模式下的行式（JSONL/NDJSON）本地分段投递器。
 *
 * <p>设计目标：在高吞吐场景用磁盘分段 + 文件接管避免内存积压与大 JSON 批次。要点：</p>
 * <ul>
 *   <li>目录按应用名隔离（{@code lines-<appName>}），启动时通过 {@code .lock} 文件锁确保同一目录只有一个生产者；</li>
 *   <li>文件生命周期：{@code .writing}（正在追加）→ {@code .ready}（原子改名封口）→ {@code .sending}（重放中）；
 *       损坏文件改为 {@code .bad}；重放只读取已封口的 ready 文件，不读正在写的分段；</li>
 *   <li>写入使用追加 + FD sync；失败时截断回写入前长度保证不留下半条记录；</li>
 *   <li>每个文件记录数达到 spoolRecordsPerFile 时封口；文件数占用达到 spoolMaxFiles 时暂停采集；</li>
 *   <li>NDJSON 格式：首行 kind=batch 携带 v2 元数据与 count，后续每行为 event 或 completion；</li>
 *   <li>发送优先走性能模式 {@code /files} 端点（GZIP 整个分段 + X-Lens-Digest SHA-256 校验，413 时回退逐批发送）；
 *       否则解析分段后逐批发普通事件端点；</li>
 *   <li>编码阶段用有界流限制展开后大小（性能模式 10 MiB，普通模式 4 MiB），避免持有完整未压缩请求。</li>
 * </ul>
 *
 * <p>磁盘 spool 只是投递缓冲，不是本地 Story Catalog；确认成功后才删除文件。</p>
 */
@Slf4j
final class LineDelivery implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int LIMIT=10*1024*1024;
    private final LensClientProperties config;
    private final Path dir;
    private FileChannel owner;
    private FileLock lock;
    private volatile boolean online, events, files, lines, blocked;
    private volatile int occupied;
    private Path active;
    private int count;
    private long sequence;

    LineDelivery(LensClientProperties config) {
        this.config=config;
        dir=Paths.get(config.getSpoolPath()).resolve("lines-"+config.getAppName().replaceAll("[^a-zA-Z0-9_.-]","_"));
        try {
            Files.createDirectories(dir);
            owner=FileChannel.open(dir.resolve(".lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            lock=owner.tryLock();
            if(lock==null)throw new IOException("Directory busy");
            for(Path p:list()) {
                occupied++;
                if(!p.toString().endsWith(".ready") && !p.toString().endsWith(".bad")) {
                    try { parse(p); move(p,".ready"); }
                    catch(Exception corrupt){move(p,".bad");}
                }
            }
        } catch(Exception e) {
            blocked=true;
            log.warn("Lens spool unavailable, collection paused",e);
        }
    }

    private List<Path> list() throws IOException {
        try(Stream<Path> s=Files.list(dir)){
            return s.filter(p->p.getFileName().toString().matches("[0-9]+-[a-f0-9-]+[.](writing|ready|sending|bad)"))
                    .sorted().collect(Collectors.toList());
        }
    }

    private Path move(Path p,String suffix)throws IOException{
        String n=p.getFileName().toString();
        return Files.move(p,p.resolveSibling(n.substring(0,n.lastIndexOf('.'))+suffix),StandardCopyOption.ATOMIC_MOVE);
    }

    boolean canCollect(){return lock!=null && !blocked && occupied<config.getSpoolMaxFiles();}
    boolean canSend(){return online && events;}
    int occupied(){return occupied;}
    private synchronized void reserve() throws IOException {
        if(lock==null || occupied>=config.getSpoolMaxFiles())throw new IOException("File capacity exhausted");
        occupied++;
    }
    private synchronized void release(){occupied--;}

    private static void row(OutputStream stream,String kind,Object data,int size)throws IOException{
        ObjectNode root=JSON.createObjectNode();
        root.put("kind",kind);
        if(size>0)root.put("count",size);
        root.set("data",JSON.valueToTree(data));
        stream.write(JSON.writeValueAsBytes(root));
        stream.write(10);
    }

    static void write(EventBatch b,OutputStream stream)throws IOException{
        ObjectNode h=JSON.createObjectNode();
        h.put("schemaVersion",b.getSchemaVersion());
        h.set("buildIdentity",JSON.valueToTree(b.getBuildIdentity()));
        h.put("appName",b.getAppName());
        h.put("instanceId",b.getInstanceId());
        h.put("bootId",b.getBootId());
        h.put("batchSequence",b.getBatchSequence());
        h.put("statusObservedAt",b.getStatusObservedAt());
        h.set("integrations",JSON.valueToTree(b.getIntegrations()));
        row(stream,"batch",h,size(b));
        for(EventRecord e:b.getEvents())row(stream,"event",e,0);
        for(TraceCompletion t:b.getCompletions())row(stream,"completion",t,0);
    }

    static int size(EventBatch b){return b.getEvents().size()+b.getCompletions().size();}

    static List<EventBatch> parse(Path file)throws IOException{
        List<EventBatch> result=new ArrayList<>();
        try(BufferedReader br=Files.newBufferedReader(file,StandardCharsets.UTF_8)){
            for(String s;(s=br.readLine())!=null;){
                JsonNode header=JSON.readTree(s);
                int n=header.path("count").asInt();
                if(n<1 || n>500 || !"batch".equals(header.path("kind").asText()))throw new IOException();
                EventBatch b=JSON.treeToValue(header.get("data"),EventBatch.class);
                for(int i=0;i<n;i++){
                    String line=br.readLine();
                    if(line==null)throw new EOFException();
                    JsonNode item=JSON.readTree(line);
                    if("event".equals(item.path("kind").asText()))b.getEvents().add(JSON.treeToValue(item.get("data"),EventRecord.class));
                    else if("completion".equals(item.path("kind").asText()))b.getCompletions().add(JSON.treeToValue(item.get("data"),TraceCompletion.class));
                    else throw new IOException();
                }
                result.add(b);
            }
        }
        if(result.isEmpty())throw new EOFException();
        return result;
    }

    boolean append(EventBatch b){
        try{
            if(count+size(b)>config.getSpoolRecordsPerFile())seal();
            if(active==null){
                reserve();
                try {
                    sequence=Math.max(sequence+1,System.currentTimeMillis());
                    active=Files.createFile(dir.resolve(sequence+"-"+UUID.randomUUID()+".writing"));
                }catch(IOException e){release();throw e;}
            }
            long before=Files.size(active);
            try(FileOutputStream f=new FileOutputStream(active.toFile(),true)){
                BufferedOutputStream out=new BufferedOutputStream(f);
                write(b,out);out.flush();f.getFD().sync();
            }catch(IOException e){
                try(FileChannel f=FileChannel.open(active,StandardOpenOption.WRITE)){f.truncate(before);}
                throw e;
            }
            count+=size(b);
            blocked=false;
            if(count>=config.getSpoolRecordsPerFile()){
                try{seal();}catch(IOException retryLater){blocked=true;}
            }
            return true;
        }catch(Exception e){blocked=true;return false;}
    }

    void finishRound(boolean force){
        if(force || (online && files) || !canCollect())try{seal();}catch(IOException e){blocked=true;}
    }

    private void seal()throws IOException{
        if(active!=null && count>0){move(active,".ready");active=null;count=0;}
    }

    private HttpURLConnection post(String endpoint,String type,byte[] body,String digest,int count)throws IOException {
        HttpURLConnection connection=(HttpURLConnection)new URL(endpoint).openConnection();
        connection.setConnectTimeout((int)Math.max(1,config.getTransportConnectTimeoutMs()));
        connection.setReadTimeout((int)Math.max(1,config.getTransportRequestTimeoutMs()));
        connection.setRequestMethod("POST");
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(body.length);
        connection.setRequestProperty("X-Lens-Count",Integer.toString(count));
        connection.setRequestProperty("Content-Type",type);
        connection.setRequestProperty("Content-Encoding","gzip");
        connection.setRequestProperty("X-DLZ-Lens-Schema","2");
        if(digest!=null)connection.setRequestProperty("X-Lens-Digest",digest);
        if(config.getToken()!=null)connection.setRequestProperty("Authorization","Bearer "+config.getToken());
        try(OutputStream out=connection.getOutputStream()){out.write(body);}
        return connection;
    }

    private volatile EventBatch checked;
    private volatile byte[] checkedBody;
    private volatile boolean checkedLines;

    private static class Limit extends IOException {}

    // Bound expansion while encoding. Do not retain the full uncompressed request.
    private byte[] encode(EventBatch b,boolean ndjson)throws IOException{
        int limit=lines?LIMIT:4*1024*1024;
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(GZIPOutputStream gzip=new GZIPOutputStream(buf)){
            OutputStream bounded=new OutputStream(){
                int left=limit;
                public void write(int v)throws IOException{
                    if(--left<0)throw new Limit();
                    gzip.write(v);
                }
                public void write(byte[] bytes,int off,int len)throws IOException{
                    if((left-=len)<0)throw new Limit();
                    gzip.write(bytes,off,len);
                }
            };
            if(ndjson)write(b,bounded);else JSON.writeValue(bounded,b);
        }
        if(buf.size()>limit)throw new Limit();
        return buf.toByteArray();
    }

    boolean prepare(EventBatch batch){
        try{
            checkedLines=lines;
            checkedBody=encode(batch,checkedLines);
            checked=batch;
            return true;
        }catch(IOException invalid){return false;}
    }

    void releaseBody(){checked=null;checkedBody=null;}

    boolean send(EventBatch b){
        HttpURLConnection conn=null;
        int n=size(b);
        boolean useLines=lines && n>0;
        try{
            boolean cached=b==checked && useLines==checkedLines;
            byte[] body=cached?checkedBody:encode(b,useLines);
            conn=post(config.getServerEndpoint(),useLines?"application/x-ndjson":"application/json",body,null,n);
            if(conn.getResponseCode()!=200)return false;
            try(InputStream in=conn.getInputStream()){
                EventAcknowledgement ack=JSON.readValue(in,EventAcknowledgement.class);
                if(!b.getBootId().equals(ack.getBootId()) || b.getBatchSequence()!=ack.getBatchSequence()
                        || ack.getRejectedCount()!=0 || ack.getDuplicateCount()<0 || ack.getAcceptedCount()<0
                        || (long)ack.getAcceptedCount()+ack.getDuplicateCount()!=n || (n>0&&!ack.isDurable()))return false;
            }
            if(n==0){
                lines="1".equals(conn.getHeaderField("X-Lens-Ndjson"));
                events=!"false".equals(conn.getHeaderField("X-Lens-Events"));
                files=!"false".equals(conn.getHeaderField("X-Lens-Files"));
            }
            return true;
        }catch(Exception e){return false;}
        finally{if(conn!=null)conn.disconnect();}
    }

    void heartbeat(EventBatch batch){online=send(batch);}
    void refused(){events=false;}

    private boolean transfer(Path file)throws Exception{
        if(lines && Files.size(file)<=LIMIT){
            java.security.MessageDigest sha=java.security.MessageDigest.getInstance("SHA-256");
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            try(GZIPOutputStream gzip=new GZIPOutputStream(buf);
                InputStream in=new java.security.DigestInputStream(Files.newInputStream(file),sha)){
                byte[] data=new byte[16384];
                for(int n;(n=in.read(data))>=0;)gzip.write(data,0,n);
            }
            StringBuilder digest=new StringBuilder();
            for(byte v:sha.digest())digest.append(String.format("%02x",v&255));
            String endpoint=config.getServerEndpoint().replaceFirst("/events$","/files");
            HttpURLConnection conn=post(endpoint,"application/gzip",buf.toByteArray(),digest.toString(),0);
            try{
                if(conn.getResponseCode()!=413){
                    if(conn.getResponseCode()!=200)return false;
                    try(BufferedReader br=new BufferedReader(new InputStreamReader(conn.getInputStream(),StandardCharsets.UTF_8))){
                        return digest.toString().equals(br.readLine());
                    }
                }
            }finally{conn.disconnect();}
        }
        if(!events)return false;
        for(EventBatch b:parse(file))if(!send(b))return false;
        return true;
    }

    void replay(){
        if(!online || !files || lock==null)return;
        try{
            for(Path p:list()){
                if(!p.toString().endsWith(".ready"))continue;
                Path file=move(p,".sending");
                boolean ok=false;
                try{ok=transfer(file);}
                finally{
                    if(ok){Files.delete(file);release();blocked=false;}
                    else move(file,".ready");
                }
                if(!ok)return;
            }
        }catch(Exception ignored){files=false;}
    }

    public void close(){
        finishRound(true);
        try{if(owner!=null)owner.close();}catch(IOException ignored){}
    }
}
