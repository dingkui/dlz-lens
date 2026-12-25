package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;

/**
 * OkHttp 采集拦截器：记录 HTTP 调用的方法、URL、耗时、状态码与成功/失败。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>通过 {@link ObjectProvider} 懒解析 collector，collector 不可用或未启动时零开销直通，不改变请求；</li>
 *   <li>跨应用透传：发起调用前把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头；</li>
 *   <li>拦截器自身异常全部被捕获并上报 {@code captureFailed("http.okhttp")}，业务请求与异常原样返回/抛出；</li>
 *   <li>状态码小于 400 视为成功；耗时以单调时钟测量到拿到响应为止。</li>
 * </ul>
 */
@Slf4j
public class LensOkHttpInterceptor implements Interceptor {

    /** 跨应用 Trace 透传请求头名 */
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造拦截器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public LensOkHttpInterceptor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * 拦截 OkHttp 调用：注入 traceId、采集请求/响应元数据并结束一次采集。
     * 采集任何环节失败都不影响原始请求执行与异常传播。
     */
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

    /**
     * 为一次请求创建采集记录：方法 + URL 作为 target，URL 截断到 2000 字符，数据源标记为 okhttp。
     * 跳过栈深度 3，用于调用方定位时过滤掉 OkHttp/Lens 自身栈帧。
     */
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

    /**
     * 结束采集并回填状态码；采集异常只上报降级，不影响业务。
     */
    private void finish(CaptureService collector, CaptureRecord record, int status, long start,
                        boolean success, Throwable error) {
        try {
            HttpCaptureMetadata.status(record, status);
            collector.finish(record, start, success, error);
        } catch (Throwable ignored) { collector.captureFailed("http.okhttp");}
    }
}