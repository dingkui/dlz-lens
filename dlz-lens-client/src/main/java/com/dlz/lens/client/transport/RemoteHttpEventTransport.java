package com.dlz.lens.client.transport;

import com.dlz.lens.client.capture.CaptureSuppression;
import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPOutputStream;

/**
 * HTTP/HTTPS 远程传输实现：异步批量发送、gzip 压缩、至少一次重试与可选磁盘 spool。
 *
 * <p>工作机制：</p>
 * <ul>
 *   <li>业务线程只调用 {@link #publish} / {@link #complete} 入有界队列（{@code LinkedBlockingQueue}），
 *       队列满或关闭后按故事实例累计丢弃数；</li>
 *   <li>后台守护线程 {@code dlz-lens-event-transport} 负责组批、压缩和发送；默认每 30 秒发送一次空批次心跳
 *       上报安装状态（心跳不阻塞队列积压）；</li>
 *   <li>批次信封携带 buildIdentity、appName、instanceId、bootId、递增 batchSequence、statusObservedAt 与集成状态；</li>
 *   <li>确认校验：HTTP 200 且响应的 bootId/batchSequence 匹配、无拒绝、计数完整、非空批次 durable=true 才视为成功；</li>
 *   <li>失败重试：最多重试 2 次（指数退避 250ms 起 + 随机抖动，尊重服务端 retryAfterMs）；仍失败则写 spool（若开启），
 *       否则计入丢弃；spool 中最早批次优先重发，确认后才删除；</li>
 *   <li>性能模式开启时改用 {@link LineDelivery}（文件/NDJSON 路径），普通模式使用 {@link FileEventSpool}；</li>
 *   <li>发送期间通过 CaptureSuppression 抑制采集，避免上报 HTTP 自身进入用户故事。</li>
 * </ul>
 *
 * <p>配置来自 {@link LensClientProperties}（serverUrl、token、批量大小、刷新间隔、超时、spool 开关与上限等）。</p>
 */
@Slf4j
public final class RemoteHttpEventTransport implements EventTransport {
    private final LensClientProperties properties;
    private final LinkedBlockingQueue<Item> queue;
    private final Object admission = new Object();
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicLong batchSequence = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong deliveredBatches = new AtomicLong(), failedBatches = new AtomicLong();
    private volatile long lastSuccessAt, lastFailureAt;
    private volatile boolean lastDeliveryFailed;
    private volatile HttpURLConnection activeConnection;
    private final String bootId = UUID.randomUUID().toString().replace("-", "");
    private final Thread worker;
    private final LineDelivery line;
    private Thread heart, replay;
    private final AtomicLong estimate = new AtomicLong();
    private EventBatch pendingBatch;
    private final java.util.ArrayDeque<List<Item>> split = new java.util.ArrayDeque<>();
    private List<Item> pendingItems;
    private int pendingWeight;

    public boolean canCollect() {
        return line == null || (line.canCollect() && estimate.get()<properties.getBufferMaxBytes() && queue.remainingCapacity()>0);
    }

    private boolean offer(Item item) {
        if(line==null)return queue.offer(item);
        if(!canCollect())return false;
        estimate.addAndGet(item.weight());
        if(!queue.offer(item)){estimate.addAndGet(-item.weight());return false;}
        if(!canCollect())admission.notifyAll();
        return true;
    }

    private Thread periodic(String name,long period,Runnable task) {
        Thread thread=new Thread(()->{
            while(running.get()){
                try{CaptureSuppression.run(task::run);}
                catch(Exception ignored){failedBatches.incrementAndGet();}
                try{Thread.sleep(Math.max(50,period));}
                catch(InterruptedException stop){return;}
            }
        },name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private void flushLines(boolean closing) {
        int left=queue.size();
        boolean spill=closing || !line.canSend() || !canCollect() || pendingBatch!=null;
        while(left>0 || pendingBatch!=null || !split.isEmpty()){
            if(pendingBatch==null){
                int n=Math.min(left,Math.min(500,Math.min(properties.getSpoolRecordsPerFile(),properties.getTransportBatchSize())));
                if(split.isEmpty()){
                    pendingItems=new ArrayList<>();
                    queue.drainTo(pendingItems,Math.max(1,n));
                    if(pendingItems.isEmpty())break;
                    left-=pendingItems.size();
                }else pendingItems=split.removeFirst();
                pendingBatch=batch(pendingItems);
                pendingWeight=pendingItems.stream().mapToInt(Item::weight).sum();
                if(!line.prepare(pendingBatch)){
                    int mid=pendingItems.size()/2;
                    if(mid==0){
                        dropped.incrementAndGet();
                        estimate.addAndGet(-pendingWeight);
                    }else{
                        split.addFirst(new ArrayList<>(pendingItems.subList(mid,pendingItems.size())));
                        split.addFirst(new ArrayList<>(pendingItems.subList(0,mid)));
                    }
                    pendingBatch=null;
                    pendingItems=null;
                    continue;
                }
            }
            if(!spill){
                if(line.send(pendingBatch)){
                    lastSuccessAt=System.currentTimeMillis();deliveredBatches.incrementAndGet();lastDeliveryFailed=false;
                }else{
                    failedBatches.incrementAndGet();lastDeliveryFailed=true;lastFailureAt=System.currentTimeMillis();
                    line.refused();spill=true;
                }
            }
            if(spill && !line.append(pendingBatch))break;
            estimate.addAndGet(-pendingWeight);
            pendingBatch=null;
            pendingItems=null;
            line.releaseBody();
        }
        line.finishRound(closing);
    }

    private void lineLoop(){
        try{
            while(running.get()){
                synchronized(admission){
                    if(running.get() && (canCollect() || pendingBatch!=null || queue.isEmpty()))
                        admission.wait(Math.max(50,properties.getTransportFlushIntervalMs()));
                }
                if(running.get())CaptureSuppression.run(()->flushLines(false));
            }
        }catch(InterruptedException stop){Thread.interrupted();}
        catch(Exception error){log.warn("Lens transport stopped",error);}
        finally{
            flushLines(true);
            dropped.addAndGet(queue.size()+split.stream().mapToInt(List::size).sum()+(pendingBatch==null?0:LineDelivery.size(pendingBatch)));
            line.close();
        }
    }
    private final FileEventSpool spool;
    private final BuildIdentity buildIdentity;
    private final java.util.function.Supplier<java.util.Map<String, String>> integrations;
    private long lastHeartbeatAt;
    private volatile com.dlz.lens.client.capture.RemotePolicy policy;
    private Thread control;

    public synchronized void attachPolicy(com.dlz.lens.client.capture.RemotePolicy value) {
        policy=value;
        if(control==null) control=periodic("lens-control",Math.max(1000,properties.getHeartbeatIntervalMs()),this::refreshPolicy);
    }
    private void refreshPolicy() {
        HttpURLConnection connection=null;
        try {
            com.dlz.lens.protocol.transport.CaptureHeartbeat status=policy.status();
            status.setAppName(properties.getAppName()); status.setInstanceId(properties.getInstanceId());
            status.setBootId(bootId); status.setBuildId(buildIdentity.getBuildId()); status.setBuildVersion(buildIdentity.getVersion());
            String url=properties.getServerEndpoint().replaceFirst("/events$","/heartbeat");
            connection=(HttpURLConnection)new URL(url).openConnection();
            connection.setRequestMethod("POST");connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(1500);connection.setReadTimeout(3000);connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Authorization","Bearer "+properties.getToken());
            try(java.io.OutputStream out=connection.getOutputStream()){mapper.writeValue(out,status);}
            if(connection.getResponseCode()==200) {
                try(java.io.InputStream in=connection.getInputStream()){
                    policy.apply(mapper.readValue(in,com.dlz.lens.protocol.transport.CaptureHeartbeat.Reply.class));
                }
            }
        } catch(Exception unavailable) {
            // An older Admin still accepts the normal status batch. An outage never extends a temporary policy.
        } finally { if(connection!=null) connection.disconnect(); }
    }
    private final ConcurrentHashMap<String, AtomicInteger> droppedByStory =
            new ConcurrentHashMap<>();

    public RemoteHttpEventTransport(LensClientProperties properties) {
        this(
                properties,
                com.dlz.lens.client.context.BuildIdentities.detect(
                        properties.getAppName(), properties.getBuildVersion()));
    }

    public RemoteHttpEventTransport(LensClientProperties properties, BuildIdentity buildIdentity) {
        this(properties, buildIdentity, java.util.Collections::emptyMap);
    }

    public RemoteHttpEventTransport(
            LensClientProperties properties,
            BuildIdentity buildIdentity,
            java.util.function.Supplier<java.util.Map<String, String>> integrations) {
        this.properties = properties;
        this.buildIdentity = buildIdentity;
        this.integrations = integrations;
        this.queue =
                new LinkedBlockingQueue<>(Math.max(100, properties.getTransportQueueCapacity()));
        this.line = properties.isPerformanceEnabled() ? new LineDelivery(properties) : null;
        this.spool = line==null ? createSpool(properties) : null;
        if(line!=null){
            heart=periodic("lens-heartbeat",properties.getHeartbeatIntervalMs(),
                    ()->line.heartbeat(batch(java.util.Collections.emptyList())));
            replay=periodic("lens-replay",properties.getFileReplayIntervalMs(),line::replay);
        }
        this.worker = new Thread(this::run, "dlz-lens-event-transport");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    private FileEventSpool createSpool(LensClientProperties properties) {
        if (!properties.isSpoolEnabled()) return null;
        try {
            return new FileEventSpool(
                    Paths.get(properties.getSpoolPath()), properties.getSpoolMaxBytes());
        } catch (Exception e) {
            log.warn("[dlz-lens] Event spool unavailable; delivery buffer disabled");
            return null;
        }
    }

    @Override
    public void publish(EventRecord record) {
        synchronized (admission) {
            if (!running.get()) {
                markDropped(record == null ? null : record.getStoryInstanceId());
                return;
            }
            if (!offer(Item.event(record)))
                markDropped(record == null ? null : record.getStoryInstanceId());
        }
    }

    @Override
    public void complete(TraceCompletion completion) {
        synchronized (admission) {
            if (completion == null) return;
            if (!running.get()) {
                dropped.incrementAndGet();
                return;
            }
            AtomicInteger storyDrops = droppedByStory.remove(completion.getStoryInstanceId());
            if (storyDrops != null)
                completion.setDroppedEventCount(
                        completion.getDroppedEventCount() + storyDrops.get());
            if (!offer(Item.completion(completion))) {
                dropped.incrementAndGet();
                log.warn(
                        "[dlz-lens] Dropped a trace completion because transport queue is full: {}",
                        completion.getStoryInstanceId());
            }
        }
    }

    private void markDropped(String storyInstanceId) {
        dropped.incrementAndGet();
        if (storyInstanceId != null
                && droppedByStory.size() < queue.remainingCapacity() + queue.size())
            droppedByStory
                    .computeIfAbsent(storyInstanceId, ignored -> new AtomicInteger())
                    .incrementAndGet();
    }

    private void run() {
        if(line!=null){lineLoop();return;}
        try {
            while (running.get()) {
                try {
                    // Status bypasses the durable event backlog: it reports current installation
                    // even without requests.
                    if (System.currentTimeMillis() - lastHeartbeatAt >= Math.max(1000,properties.getHeartbeatIntervalMs())) {
                        lastHeartbeatAt = System.currentTimeMillis();
                        send(batch(java.util.Collections.emptyList()));
                    }
                    if (!deliverSpool()) {
                        TimeUnit.MILLISECONDS.sleep(
                                Math.min(
                                        1000,
                                        Math.max(100, properties.getTransportFlushIntervalMs())));
                        continue;
                    }
                    Item first =
                            queue.poll(
                                    Math.min(
                                            30000,
                                            Math.max(50, properties.getTransportFlushIntervalMs())),
                                    TimeUnit.MILLISECONDS);
                    if (first == null) continue;
                    List<Item> items = new ArrayList<>();
                    items.add(first);
                    queue.drainTo(
                            items,
                            Math.min(1000, Math.max(1, properties.getTransportBatchSize())) - 1);
                    EventBatch batch = batch(items);
                    if (!deliver(batch) && !spool(batch)) dropped.addAndGet(items.size());
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable e) {
                    log.debug(
                            "[dlz-lens] Event transport worker failed: {}",
                            e.getClass().getSimpleName());
                }
            }
        } finally {
            preserveQueued();
        }
    }

    private void preserveQueued() {
        List<Item> pending = new ArrayList<>();
        while (!queue.isEmpty()) {
            queue.drainTo(pending, Math.min(1000, Math.max(1, properties.getTransportBatchSize())));
            if (!pending.isEmpty() && !spool(batch(pending))) dropped.addAndGet(pending.size());
            pending.clear();
        }
    }

    /** Returns false when a pending durable batch cannot be delivered yet. */
    private boolean deliverSpool() {
        if (spool == null) return true;
        FileEventSpool.StoredBatch stored = spool.oldest();
        if (stored == null) return true;
        if (!deliver(stored.getBatch())) return false;
        spool.acknowledge(stored);
        return true;
    }

    private EventBatch batch(List<Item> items) {
        EventBatch batch = new EventBatch();
        batch.setBuildIdentity(buildIdentity);
        batch.setAppName(properties.getAppName());
        batch.setInstanceId(properties.getInstanceId());
        batch.setBootId(bootId);
        batch.setStatusObservedAt(System.currentTimeMillis());
        batch.setIntegrations(integrations.get());
        batch.setBatchSequence(batchSequence.incrementAndGet());
        for (Item item : items) {
            if (item.record != null) {
                if(policy!=null) policy.protect(item.record);
                batch.getEvents().add(item.record);
            }
            if (item.completion != null) batch.getCompletions().add(item.completion);
        }
        return batch;
    }

    // Confined to the sender thread. Heartbeats do not hold up queued deliveries.
    private int retryAfterSeconds;

    private boolean deliver(EventBatch batch) {
        for (int attempt = 0; running.get(); attempt++) {
            if (send(batch)) return true;
            if (retryAfterSeconds < 0 || attempt >= 2) break;
            long delay = Math.max(250L << attempt, 1000L * retryAfterSeconds);
            try {
                TimeUnit.MILLISECONDS.sleep(delay + java.util.concurrent.ThreadLocalRandom.current()
                        .nextLong(1 + delay / 4));
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }

    private boolean send(EventBatch batch) {
        retryAfterSeconds = -1;
        if (!running.get()) return false;
        HttpURLConnection connection = null;
        try {
            byte[] body = gzip(mapper.writeValueAsBytes(batch));
            connection =
                    (HttpURLConnection) new URL(properties.getServerEndpoint()).openConnection();
            activeConnection = connection;
            if (!running.get()) return false;
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(
                    (int) Math.max(1, Math.min(30000, properties.getTransportConnectTimeoutMs())));
            connection.setReadTimeout(
                    (int) Math.max(1, Math.min(30000, properties.getTransportRequestTimeoutMs())));
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Content-Encoding", "gzip");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty(
                    "X-DLZ-Lens-Schema", String.valueOf(EventBatch.SCHEMA_VERSION));
            if (hasText(properties.getToken()))
                connection.setRequestProperty("Authorization", "Bearer " + properties.getToken());
            final HttpURLConnection target = connection;
            CaptureSuppression.run(
                    () -> {
                        try (OutputStream output = target.getOutputStream()) {
                            output.write(body);
                        }
                        int status = target.getResponseCode();
                        if (status == 429 || status == 503) {
                            retryAfterSeconds = Math.min(10, Math.max(0,
                                    target.getHeaderFieldInt("Retry-After", 0)));
                        }
                        if (status < 200 || status >= 300)
                            throw new IllegalStateException("Server returned " + status);
                        try (InputStream input = target.getInputStream()) {
                            com.dlz.lens.protocol.transport.EventAcknowledgement ack =
                                    mapper.readValue(
                                            input,
                                            com.dlz.lens.protocol.transport.EventAcknowledgement
                                                    .class);
                            int count = batch.getEvents().size() + batch.getCompletions().size();
                            if (!batch.getBootId().equals(ack.getBootId())
                                    || batch.getBatchSequence() != ack.getBatchSequence()
                                    || ack.getRejectedCount() != 0
                                    || ack.getAcceptedCount() < 0
                                    || ack.getDuplicateCount() < 0
                                    || (count > 0
                                            && (!ack.isDurable()
                                                    || (long) ack.getAcceptedCount()
                                                                    + ack.getDuplicateCount()
                                                            != count)))
                                throw new IllegalStateException("Unconfirmed event batch");
                        }
                    });
            lastSuccessAt = System.currentTimeMillis();
            if (deliveredBatches.incrementAndGet() == 1 || lastDeliveryFailed)
                log.info("[dlz-lens] Remote delivery confirmed; batch accepted by Admin");
            lastDeliveryFailed = false;
            return true;
        } catch (Throwable e) {
            lastFailureAt = System.currentTimeMillis();
            failedBatches.incrementAndGet();
            if (!lastDeliveryFailed)
                log.warn(
                        "[dlz-lens] Remote delivery failed; check server URL, ingestion Token and"
                            + " connectivity. spool={}",
                        spool != null);
            lastDeliveryFailed = true;
            return false;
        } finally {
            if (connection != null) connection.disconnect();
            activeConnection = null;
        }
    }

    private boolean spool(EventBatch batch) {
        if (!running.get()) Thread.interrupted();
        return spool != null && spool.write(batch);
    }

    private byte[] gzip(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(data);
        }
        return out.toByteArray();
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    @Override
    public long getDroppedCount() {
        return dropped.get();
    }

    @Override
    public int getQueueSize() {
        return queue.size();
    }

    @Override
    public java.util.Map<String, Object> getDiagnostics() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put(
                "state", lastDeliveryFailed ? "WARNING" : lastSuccessAt > 0 ? "READY" : "WAITING");
        result.put("deliveredBatches", deliveredBatches.get());
        result.put("failedAttempts", failedBatches.get());
        result.put("lastSuccessAt", lastSuccessAt);
        result.put("lastFailureAt", lastFailureAt);
        result.put("queueSize", getQueueSize());
        result.put("droppedCount", getDroppedCount());
        result.put("spoolActive", spool != null || line!=null);
        if(line!=null){
            result.put("estimatedBytes",estimate.get());
            result.put("spoolFiles",line.occupied());
            result.put("canCollect",canCollect());
            result.put("canSend",line.canSend());
        }
        result.put("workerAlive", worker.isAlive());
        return result;
    }

    @Override
    public void close() {
        synchronized (admission) {
            running.set(false);
        }
        HttpURLConnection connection = activeConnection;
        if (connection != null) connection.disconnect();
        if(control!=null) control.interrupt();
        if(line!=null){
            heart.interrupt();
            replay.interrupt();
            synchronized(admission){admission.notifyAll();}
        }else worker.interrupt();
        try {
            worker.join(line==null ? 2000 : 6000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class Item {
        private final EventRecord record;
        private final TraceCompletion completion;

        private Item(EventRecord record, TraceCompletion completion) {
            this.record = record;
            this.completion = completion;
        }

        int weight(){
            if(record==null)return 2048;
            return 2048+(record.getCallStack()==null?0:record.getCallStack().size()*256)
                    +(record.getSql()==null?0:record.getSql().length()*2)
                    +(record.getExceptionDetails()==null?0:record.getExceptionDetails().size()*12000);
        }

        static Item event(EventRecord record) {
            return new Item(record, null);
        }

        static Item completion(TraceCompletion completion) {
            return new Item(null, completion);
        }
    }
}
