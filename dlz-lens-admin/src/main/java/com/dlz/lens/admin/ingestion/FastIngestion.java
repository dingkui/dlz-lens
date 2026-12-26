package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/**
 * 高性能接收管线：有界解码、字典准备与单一事务日志写入器。
 *
 * <p>实现要点：使用独立 compute 线程池做解析/脱敏、单线程 writer 顺序写日志，并通过 Semaphore 严格限制内存字节、输入/输出队列、并发读文件与写队列数量；HTTP 请求使用 DeferredResult 异步等待结果；支持把文件接收内容落到 inbox 目录并定时重放，异常仅记录告警不中断服务。</p>
 */
@Slf4j
final class FastIngestion implements AutoCloseable {
    static final int LIMIT = 10 * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final EventIngestionService service;
    private final ThreadPoolExecutor compute, writer;
    private final Semaphore input, output, readers = new Semaphore(16), fileWriter = new Semaphore(1);
    private final Semaphore memory;
    private final ScheduledExecutorService replay;
    private final Path inbox;
    private final int fileLimit;

    private static ThreadPoolExecutor pool(int count, String name) {
        return new ThreadPoolExecutor(count,count,0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(128), r -> daemon(r,name));
    }

    private static Thread daemon(Runnable r,String name) {
        Thread t=new Thread(r,name); t.setDaemon(true); return t;
    }

    FastIngestion(EventIngestionService service,LensAdminProperties config,Path inbox) throws IOException {
        this.service=service;
        this.inbox=Files.createDirectories(inbox);
        fileLimit=config.getFileQueueMaxFiles();
        memory=new Semaphore(config.getMaxInflightBytes());
        compute=pool(config.getComputeThreads(),"lens-compute");
        writer=pool(1,"lens-write");
        input=new Semaphore(config.getComputeQueueCapacity());
        output=new Semaphore(config.getWriteQueueCapacity());
        if (memory.availablePermits()<2*LIMIT || fileLimit<1 || input.availablePermits()<1000 || output.availablePermits()<1000)
            throw new IllegalArgumentException("Invalid Lens queue capacity");
        replay=Executors.newSingleThreadScheduledExecutor(r -> daemon(r,"lens-file-reader"));
        replay.scheduleWithFixedDelay(this::replay,1,1,TimeUnit.SECONDS);
    }

    private static byte[] read(InputStream in) throws IOException {
        byte[] bytes=in.readNBytes(LIMIT+1);
        if(bytes.length>LIMIT) throw new TooLarge();
        return bytes;
    }

    private static class TooLarge extends IOException {}

    private static InputStream decode(byte[] bytes,boolean gzip) throws IOException {
        InputStream in=new ByteArrayInputStream(bytes);
        if(!gzip)return in;
        return new FilterInputStream(new GZIPInputStream(in)) {
            int remaining=LIMIT;
            public int read(byte[] b,int off,int len)throws IOException{
                int n=super.read(b,off,Math.min(len,remaining+1));
                if(n>0 && (remaining-=n)<0)throw new TooLarge();
                return n;
            }
            public int read()throws IOException{
                int n=super.read();
                if(n>=0 && --remaining<0)throw new TooLarge();
                return n;
            }
        };
    }

    static PackedBatch.Prepared lines(BufferedReader in) throws IOException {return lines(in,false,null);}
    private static PackedBatch.Prepared lines(BufferedReader in,boolean split,EventIngestionService receiver) throws IOException {
        String header=in.readLine();
        if(header==null)return null;
        JsonNode root=JSON.readTree(header);
        int n=root.path("count").asInt(-1);
        if(n<1 || n>500 || !root.path("kind").asText().equals("batch"))throw new IOException("Invalid header");
        EventBatch batch=JSON.treeToValue(root.required("data"),EventBatch.class);
        if(!batch.getEvents().isEmpty() || !batch.getCompletions().isEmpty())throw new IOException("Invalid header");
        boolean redact=receiver!=null && receiver.getPolicies()!=null && receiver.getPolicies().block(batch);
        var builder=new PackedBatch.Builder(batch,split);
        for(int i=0;i<n;i++){
            String line=in.readLine();
            if(line==null)throw new EOFException();
            JsonNode row=JSON.readTree(line);
            switch(row.path("kind").asText()){
                case "event" -> {
                    JsonNode data=row.required("data");
                    if(!data.path("id").isTextual())throw new IOException("Missing event identity");
                    EventRecord event=JSON.treeToValue(data,EventRecord.class);
                    if(!data.has("threadName"))event.setThreadName(null);
                    if(!data.has("timestamp"))event.setTimestamp(batch.getStatusObservedAt());
                    if(redact) com.dlz.lens.protocol.transport.ParameterPolicy.strip(event);
                    builder.event(event);
                }
                case "completion" -> builder.completion(JSON.treeToValue(row.required("data"),TraceCompletion.class));
                default -> throw new IOException("Invalid row");
            }
        }
        return builder.finish();
    }

    static BufferedReader reader(InputStream in){
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8.newDecoder()));
    }

    private ResponseEntity<EventAcknowledgement> reject(int code){
        return ResponseEntity.status(code).header("Retry-After","2").build();
    }

    DeferredResult<ResponseEntity<EventAcknowledgement>> receive(HttpServletRequest request){
        var result=new DeferredResult<ResponseEntity<EventAcknowledgement>>(3000L);
        result.onTimeout(()->result.setResult(reject(503)));
        int declared=request.getIntHeader("X-Lens-Count");
        int reserved=declared>0 && declared<=1000?declared:1000;
        if(!readers.tryAcquire()){result.setResult(reject(429));return result;}
        if(!input.tryAcquire(reserved)){readers.release();result.setResult(reject(429));return result;}
        if(!memory.tryAcquire(LIMIT)){
            readers.release();input.release(reserved);result.setResult(reject(429));return result;
        }
        try {
            var bytes=read(request.getInputStream());
            boolean gzip="gzip".equalsIgnoreCase(request.getHeader("Content-Encoding"));
            boolean ndjson="application/x-ndjson".equalsIgnoreCase(request.getContentType());
            compute.execute(()->{
                try(InputStream in=decode(bytes,gzip)){
                    PackedBatch.Prepared batch;
                    if(ndjson){
                        BufferedReader r=reader(in);
                        batch=lines(r,service.split(),service);
                        if(batch==null || r.readLine()!=null)throw new IOException();
                    }else batch=PackedBatch.prepare(service.enforce(JSON.readValue(read(in),EventBatch.class)),service.split());
                    if(batch.count()>reserved)throw new IOException("Count mismatch");
                    submit(batch,result);
                }catch(TooLarge size){result.setResult(reject(413));}
                catch(Exception invalid){result.setResult(reject(400));}
                finally{input.release(reserved);memory.release(LIMIT);}
            });
            readers.release();
            return result;
        }catch(RejectedExecutionException busy){result.setResult(reject(429));}
        catch(TooLarge size){result.setResult(reject(413));}
        catch(IOException|RuntimeException bad){result.setResult(reject(400));}
        readers.release();
        memory.release(LIMIT);
        input.release(reserved);
        return result;
    }

    private void submit(PackedBatch.Prepared prepared,DeferredResult<ResponseEntity<EventAcknowledgement>> result) throws IOException {
        EventBatch batch=prepared.header();
        int n=prepared.count();
        if(n==0){
            result.setResult(ResponseEntity.ok().header("X-Lens-Ndjson","1")
                    .header("X-Lens-Events",Boolean.toString(input.availablePermits()>=500 && output.availablePermits()>=500))
                    .header("X-Lens-Files",Boolean.toString(files().size()<fileLimit))
                    .body(service.accept(batch)));
            return;
        }
        var plan=service.plan(prepared);
        int cost=(plan==null?0:plan.bytes())+prepared.payload().length()+prepared.dictionary().values().stream()
                .mapToInt(v->v.length()*2+128).sum();
        if(!memory.tryAcquire(cost)){result.setResult(reject(429));return;}
        boolean submitted=false;
        try{

            if(!output.tryAcquire(n)){result.setResult(reject(429));return;}
            try{
                writer.execute(()->{
                    try{ result.setResult(ResponseEntity.ok(service.acceptPrepared(batch,prepared,plan))); }
                    catch(IllegalArgumentException conflict){result.setResult(reject(409));}
                    catch(RuntimeException failure){result.setResult(reject(503));}
                    finally{output.release(n);memory.release(cost);}
                });
                submitted=true;
            }catch(RejectedExecutionException busy){output.release(n);result.setResult(reject(429));}
        }finally{if(!submitted)memory.release(cost);}
    }

    private List<Path> files() throws IOException {
        try(var stream=Files.list(inbox)){
            return stream.filter(p->p.getFileName().toString().endsWith(".ready")).sorted().toList();
        }
    }

    ResponseEntity<String> store(HttpServletRequest request){
        if(!fileWriter.tryAcquire())return ResponseEntity.status(429).build();
        if(!memory.tryAcquire(2*LIMIT)){
            fileWriter.release();
            return ResponseEntity.status(429).build();
        }
        try{
            if(files().size()>=fileLimit)return ResponseEntity.status(429).build();
            byte[] data;
            try(InputStream gzip=decode(read(request.getInputStream()),true)){data=read(gzip);}
            String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
            if(!digest.equals(request.getHeader("X-Lens-Digest")))return ResponseEntity.badRequest().build();
            if(files().stream().anyMatch(p->p.toString().endsWith("-"+digest+".ready")))
                return ResponseEntity.ok(digest);
            try(var r=reader(new ByteArrayInputStream(data))){
                int total=0;
                for(String line;(line=r.readLine())!=null;){
                    JsonNode h=JSON.readTree(line);
                    int n=h.path("count").asInt();
                    if(n<1 || n>500 || !"batch".equals(h.path("kind").asText()))throw new IOException();
                    EventIngestionService.validate(JSON.treeToValue(h.required("data"),EventBatch.class));
                    total+=n;
                    for(int i=0;i<n;i++){
                        String row=r.readLine();
                        if(row==null || row.isBlank())throw new EOFException();
                    }
                }
                if(total<1 || total>1000)return ResponseEntity.badRequest().build();
            }catch(Exception bad){return ResponseEntity.badRequest().build();}
            Path target=inbox.resolve(System.currentTimeMillis()+"-"+digest+".ready");
            Path tmp=Files.createTempFile(inbox,"upload-",".tmp");
            try{
                Files.write(tmp,data);
                try(FileChannel channel=FileChannel.open(tmp,StandardOpenOption.WRITE)){channel.force(true);}
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE);
            }finally{Files.deleteIfExists(tmp);}
            return ResponseEntity.ok(digest);
        }catch(TooLarge size){return ResponseEntity.status(413).build();}
        catch(Exception failure){return ResponseEntity.status(503).build();}
        finally{fileWriter.release();memory.release(2*LIMIT);}
    }

    private void replay(){
        try{
            for(Path file:files()){
                boolean complete=true;
                try(var r=reader(Files.newInputStream(file))){
                    for(PackedBatch.Prepared batch;(batch=lines(r,service.split(),service))!=null;){
                        var ack=new DeferredResult<ResponseEntity<EventAcknowledgement>>();
                        submit(batch,ack);
                        for(int i=0;!ack.hasResult() && i<300;i++)Thread.sleep(10);
                        if(ack.getResult() instanceof ResponseEntity<?> conflict && conflict.getStatusCode().value()==409)
                            throw new IOException("Conflicting file delivery");
                        if(!(ack.getResult() instanceof ResponseEntity<?> response) || !response.getStatusCode().is2xxSuccessful()){
                            complete=false;break;
                        }
                    }
                }
                catch(IOException|IllegalArgumentException bad){
                    Files.move(file,file.resolveSibling(file.getFileName()+".bad"));
                    log.warn("Invalid Lens upload isolated: {}",file.getFileName());
                    continue;
                }
                if(complete)Files.deleteIfExists(file);
            }
        }catch(InterruptedException stop){Thread.currentThread().interrupt();}
        catch(Exception failure){log.warn("Lens replay failed: {}",failure.getClass().getSimpleName());}
    }

    public void close(){
        replay.shutdownNow();
        compute.shutdown();
        try{compute.awaitTermination(5,TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
        writer.shutdown();
        try{writer.awaitTermination(5,TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
    }
}
