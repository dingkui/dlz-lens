package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * RestTemplate 采集拦截器：记录 HTTP 调用的方法、URL、耗时、状态码与成功/失败。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>通过 {@link ObjectProvider} 懒解析 collector，避免与运行时装配顺序耦合；collector 不可用时零开销直通；</li>
 *   <li>跨应用透传：发起调用前把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头，
 *       下游应用的 WebTraceFilter 读到后复用同一 traceId，实现跨应用追踪；</li>
 *   <li>在 {@code finally} 中结束采集，保证成功、IOException、RuntimeException、Error 都会提交事实；</li>
 *   <li>采集异常全部被捕获并上报 {@code captureFailed("http.rest-template")}，业务响应与异常原样返回/抛出。</li>
 * </ul>
 */
@Slf4j
public class LensClientHttpRequestInterceptor implements ClientHttpRequestInterceptor {

    /** 跨应用 Trace 透传请求头名 */
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造拦截器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public LensClientHttpRequestInterceptor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * 拦截 RestTemplate 请求：注入 traceId、采集元数据、记录结果并结束采集。
     */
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
                status = responseStatusCode(response);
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

    /**
     * 通过反射读取响应状态码，兼容 Spring 5 / 6 / 7：
     * Spring 5/6 使用 {@code getRawStatusCode()}（Spring 6 已标记弃用），Spring 7 移除该方法并
     * 将 {@code getStatusCode()} 返回类型改为 {@code HttpStatusCode}。反射调用可避免共享插件
     * 按 Spring 5 编译后在 Spring 7 运行时出现方法描述符不匹配。读取失败时返回 0（未知）。
     */
    private static int responseStatusCode(ClientHttpResponse response) {
        try {
            return ((Number) ClientHttpResponse.class.getMethod("getRawStatusCode").invoke(response)).intValue();
        } catch (NoSuchMethodException missingRawStatusCode) {
            try {
                Object status = ClientHttpResponse.class.getMethod("getStatusCode").invoke(response);
                if (status instanceof Number) return ((Number) status).intValue();
                return ((Number) Class.forName("org.springframework.http.HttpStatusCode")
                        .getMethod("value").invoke(status)).intValue();
            } catch (Throwable failure) {
                return 0;
            }
        } catch (Throwable failure) {
            return 0;
        }
    }

    /**
     * 解析当前真正发起调用的业务栈帧（过滤 Lens、Spring、JDK 栈帧），仅用于调试辅助。
     */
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

    /**
     * 为一次请求创建采集记录：URL 截断到 2000 字符，数据源标记为 http，跳过栈深度 3。
     */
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