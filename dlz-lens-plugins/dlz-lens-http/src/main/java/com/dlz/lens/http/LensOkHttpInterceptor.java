package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;

/**
 * OkHttp 采集拦截器 - 记录 HTTP 调用的方法/URL/耗时/状态码/成功失败
 * <p>跨应用透传：发起调用前把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头。</p>
 * <p>通过 {@link ObjectProvider} 懒解析 collector，collector 不可用时零开销直通。</p>
 */
public class LensOkHttpInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(LensOkHttpInterceptor.class);
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public LensOkHttpInterceptor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();

        CaptureService collector;
        try { collector = collectorProvider.getIfAvailable(); }
        catch (Throwable unavailable) { return chain.proceed(request); }
        if (collector == null || !collector.isStarted()) return chain.proceed(request);
        try {
        // 跨应用透传：带上当前请求的 traceId
        String traceId = CaptureContexts.currentTraceId();
        if (traceId != null && !traceId.isEmpty()) {
            request = request.newBuilder().header(HEADER_TRACE_ID, traceId).build();
        }


        } catch (Throwable failure) { collector.captureFailed("http.okhttp"); }
        CaptureRecord record;
        try {
            record = newRecord(collector, request);
            HttpCaptureMetadata.request(record, request.method(), record.getRequestUrl(), request.headers().toMultimap(), -1);
        } catch (Throwable ignored) { collector.captureFailed("http.okhttp");
            return chain.proceed(request);
        }
        long start = System.nanoTime();
        try {
            Response response = chain.proceed(request);
            try { HttpCaptureMetadata.response(record, response.code(), response.headers().toMultimap()); } catch (Throwable ignored) { collector.captureFailed("http.okhttp"); }
            finish(collector, record, response.code(), start, response.code() < 400, null);
            return response;
        } catch (IOException e) {
            finish(collector, record, 0, start, false, e);
            throw e;
        } catch (RuntimeException e) {
            finish(collector, record, 0, start, false, e);
            throw e;
        } catch (Error e) {
            finish(collector, record, 0, start, false, e);
            throw e;
        }
    }

    private CaptureRecord newRecord(CaptureService collector, Request request) {
        String method = request.method() != null ? request.method() : "GET";
        String url = request.url() != null ? request.url().toString() : "";
        if (url.length() > 2000) url = url.substring(0, 2000);
        CaptureRecord record = collector.newRecord(ExecuteType.HTTP, method + " " + url, 3);
        record.setOperationType("HTTP");
        record.setRequestUrl(url);
        record.setRequestMethod(method);
        record.setDataSourceName("okhttp");
        return record;
    }

    private void finish(CaptureService collector, CaptureRecord record, int status, long start,
                        boolean success, Throwable error) {
        try {
            HttpCaptureMetadata.status(record, status);
            collector.finish(record, start, success, error);
        } catch (Throwable ignored) { collector.captureFailed("http.okhttp");}
    }
}
