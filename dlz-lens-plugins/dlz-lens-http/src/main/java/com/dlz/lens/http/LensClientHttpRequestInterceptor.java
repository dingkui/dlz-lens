package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * RestTemplate 采集拦截器 - 记录 HTTP 调用的方法/URL/耗时/状态码/成功失败
 * <p>通过 {@link ObjectProvider} 懒解析 collector，避免与 console 装配顺序耦合；collector 不可用时零开销直通。</p>
 * <p>跨应用透传：发起调用前把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头，
 * 下游应用（WebTraceFilter）读到后复用同一 traceId，实现跨应用追踪。</p>
 */
public class LensClientHttpRequestInterceptor implements ClientHttpRequestInterceptor {

    private static final Logger log = LoggerFactory.getLogger(LensClientHttpRequestInterceptor.class);
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public LensClientHttpRequestInterceptor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        CaptureService collector;
        try { collector = collectorProvider.getIfAvailable(); }
        catch (Throwable unavailable) { return execution.execute(request, body); }
        if (collector == null || !collector.isStarted()) return execution.execute(request, body);
        try {
            String traceId = CaptureContexts.currentTraceId();
            if (traceId != null && !traceId.isEmpty()) request.getHeaders().set(HEADER_TRACE_ID, traceId);
        } catch (Throwable failure) { collector.captureFailed("http.rest-template"); }

        CaptureRecord record;
        try {
            record = newRecord(collector, request);
            HttpCaptureMetadata.request(record, record.getRequestMethod(), record.getRequestUrl(), request.getHeaders(), body == null ? 0 : body.length);
        } catch (Throwable ignored) { collector.captureFailed("http.rest-template");
            return execution.execute(request, body);
        }
        long start = System.nanoTime();
        boolean success = true;
        Throwable error = null;
        int status = 0;
        try {
            ClientHttpResponse response = execution.execute(request, body);
            try {
                status = response.getRawStatusCode();
                HttpCaptureMetadata.response(record, status, response.getHeaders());
            } catch (Throwable ignored) { collector.captureFailed("http.rest-template");}
            success = status < 400;
            return response;
        } catch (IOException e) {
            success = false;
            error = e;
            throw e;
        } catch (RuntimeException e) {
            success = false;
            error = e;
            throw e;
        } catch (Error e) {
            success = false;
            error = e;
            throw e;
        } finally {
            try {
                HttpCaptureMetadata.status(record, status);
                collector.finish(record, start, success, error);
            } catch (Throwable ignored) { collector.captureFailed("http.rest-template");}
        }
    }

    private String caller() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        for (StackTraceElement element : stack) {
            String name = element.getClassName();
            if (!name.startsWith("com.dlz.lens.") && !name.startsWith("org.springframework.")
                    && !name.startsWith("java.") && !name.startsWith("sun.")) {
                return element.getFileName() + ":" + element.getLineNumber();
            }
        }
        return "unknown";
    }

    private CaptureRecord newRecord(CaptureService collector, HttpRequest request) {
        String method = request.getMethod() != null ? request.getMethod().name() : "GET";
        String url = request.getURI() != null ? request.getURI().toString() : "";
        if (url.length() > 2000) url = url.substring(0, 2000);

        CaptureRecord record = collector.newRecord(ExecuteType.HTTP, method + " " + url, 3);
        record.setOperationType("HTTP");
        record.setRequestUrl(url);
        record.setRequestMethod(method);
        record.setDataSourceName("http");
        return record;
    }
}
