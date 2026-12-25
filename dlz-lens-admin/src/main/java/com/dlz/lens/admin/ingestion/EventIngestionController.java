package com.dlz.lens.admin.ingestion;


import com.dlz.lens.protocol.transport.EventAcknowledgement;
import com.dlz.lens.protocol.transport.EventBatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

/**
 * 私有 Agent 数据接收控制器：暴露 Admin 根路径下的接收端点（JSON 批次、性能模式 NDJSON/文件接管、入口登记等）。
 *
 * <p>实现要点：认证与安全由 {@link ConsoleSecurityFilter} 的 agent-token 分支统一处理；解码、限流与持久化交给 {@link EventIngestionService}/{@link FastIngestion}；服务未就绪时返回 503；支持 gzip 压缩体、解压/展开大小上限与有界异步响应。</p>
 */
@RestController
public final class EventIngestionController {
    private final EventIngestionService ingestion;
    private final ObjectMapper mapper = new ObjectMapper();
    // Hold admission through completion, including disconnected clients and queued payloads.
    private final Semaphore permits = new Semaphore(16);
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), task -> {
                Thread thread = new Thread(task, "lens-ingestion");
                thread.setDaemon(true);
                return thread;
            });

    private FastIngestion fast;

    @org.springframework.beans.factory.annotation.Autowired
    public EventIngestionController(EventIngestionService service,
            com.dlz.lens.admin.config.LensAdminProperties config,
            @org.springframework.beans.factory.annotation.Value("${dlz.lens.file-queue-path:data/lens-inbox}") String path)
            throws java.io.IOException {
        this(service);
        if(config.isPerformanceEnabled())fast=new FastIngestion(service,config,java.nio.file.Paths.get(path));
    }

    @PostMapping("${dlz.lens.path:/lens}/api/ingest/v1/files")
    public ResponseEntity<String> file(HttpServletRequest request){
        return fast==null?ResponseEntity.notFound().build():fast.store(request);
    }

    public EventIngestionController(EventIngestionService ingestion) {
        this.ingestion = ingestion;
    }

    @PostMapping(
            value = "${dlz.lens.path:/lens}/api/ingest/v1/events",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public DeferredResult<ResponseEntity<EventAcknowledgement>> ingest(HttpServletRequest request) {
        if(fast!=null)return fast.receive(request);
        var result = new DeferredResult<ResponseEntity<EventAcknowledgement>>(30000L);
        result.onTimeout(() -> result.setResult(unavailable(503)));
        if (writer.isShutdown()) {
            result.setResult(unavailable(503));
            return result;
        }
        if (!permits.tryAcquire()) {
            result.setResult(unavailable(429));
            return result;
        }
        boolean submitted = false;
        try {
            byte[] body = request.getInputStream().readNBytes(4 * 1024 * 1024 + 1);
            if (body.length > 4 * 1024 * 1024) {
                result.setResult(ResponseEntity.status(413).build());
                return result;
            }
            InputStream input = new ByteArrayInputStream(body);
            if ("gzip".equalsIgnoreCase(request.getHeader("Content-Encoding")))
                input = new GZIPInputStream(input);
            final byte[] expanded;
            if (input instanceof GZIPInputStream) {
                try (InputStream decoded = input) {
                    expanded = decoded.readNBytes(4 * 1024 * 1024 + 1);
                }
            } else {
                expanded = body;
            }
            if (expanded.length > 4 * 1024 * 1024) {
                result.setResult(ResponseEntity.status(413).build());
                return result;
            }
            writer.execute(() -> {
                try {
                    EventBatch batch = mapper.readValue(expanded, EventBatch.class);
                    result.setResult(ResponseEntity.ok(ingestion.accept(batch)));
                } catch (java.io.IOException | IllegalArgumentException invalid) {
                    result.setResult(ResponseEntity.badRequest().build());
                } catch (RuntimeException failure) {
                    result.setResult(unavailable(503));
                } finally {
                    permits.release();
                }
            });
            submitted = true;
        } catch (java.io.IOException | IllegalArgumentException e) {
            result.setResult(ResponseEntity.badRequest().build());
        } catch (RejectedExecutionException shutdown) {
            result.setResult(unavailable(503));
        } finally {
            if (!submitted) permits.release();
        }
        return result;
    }

    private ResponseEntity<EventAcknowledgement> unavailable(int status) {
        return ResponseEntity.status(status).header("Retry-After", "1").build();
    }

    @jakarta.annotation.PreDestroy
    public void stop() {
        if(fast!=null)fast.close();
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) writer.shutdownNow();
        } catch (InterruptedException interrupted) {
            writer.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
