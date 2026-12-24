package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.protocol.model.SourceAnchorProvenance;
import com.dlz.lens.protocol.model.SourceAnchorRole;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import feign.Client;
import feign.Request;
import feign.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.lang.reflect.Method;

/**
 * Feign 采集客户端包装器 - 包裹 feign.Client，记录 HTTP 调用的方法/URL/耗时/状态码/成功失败
 * <p>跨应用透传：把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头。</p>
 * <p>通过 {@link ObjectProvider} 懒解析 collector，collector 不可用时零开销直通。</p>
 */
public class LensFeignClient implements Client {

    private static final Logger log = LoggerFactory.getLogger(LensFeignClient.class);
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    private final Client delegate;
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public LensFeignClient(Client delegate, ObjectProvider<? extends CaptureService> collectorProvider) {
        this.delegate = delegate;
        this.collectorProvider = collectorProvider;
    }

    @Override
    public Response execute(Request request, Request.Options options) throws IOException {
        CaptureService collector;
        try { collector = collectorProvider.getIfAvailable(); }
        catch (Throwable unavailable) { return delegate.execute(request, options); }
        if (collector == null || !collector.isStarted()) return delegate.execute(request, options);
        Request outgoing = request;
        try {
        // 跨应用透传：带上当前请求的 traceId
        String traceId = CaptureContexts.currentTraceId();

        if (traceId != null && !traceId.isEmpty()) {
            Map<String, Collection<String>> headers = new HashMap<>(request.headers());
            headers.put(HEADER_TRACE_ID, Collections.singletonList(traceId));
            outgoing = Request.create(request.httpMethod(), request.url(), headers,
                    request.body(), request.charset());
        }


        } catch (Throwable failure) { collector.captureFailed("http.feign"); }
        CaptureRecord record;
        try {
            record = newRecord(collector, outgoing);
            HttpCaptureMetadata.request(record, record.getRequestMethod(), record.getRequestUrl(), outgoing.headers(), outgoing.body() == null ? 0 : outgoing.body().length);
        } catch (Throwable ignored) { collector.captureFailed("http.feign");
            return delegate.execute(outgoing, options);
        }
        long start = System.nanoTime();
        try {
            Response response = delegate.execute(outgoing, options);
            try { HttpCaptureMetadata.response(record, response.status(), response.headers()); } catch (Throwable ignored) { collector.captureFailed("http.feign"); }
            finish(collector, record, response.status(), start, response.status() < 400, null);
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
        String method = request.httpMethod() != null ? request.httpMethod().name() : "GET";
        String url = request.url() != null ? request.url() : "";
        if (url.length() > 2000) url = url.substring(0, 2000);
        CaptureRecord record = collector.newRecord(ExecuteType.HTTP, method + " " + url, 3);
        record.setOperationType("HTTP");
        record.setRequestUrl(url);
        record.setRequestMethod(method);
        record.setDataSourceName("feign");
        enrichFeignMetadata(record, request);
        return record;
    }

    private void enrichFeignMetadata(CaptureRecord record, Request request) {
        try {
            Object template = invoke(request, "requestTemplate");
            Object metadata = template == null ? null : invoke(template, "methodMetadata");
            if (metadata == null) return;
            Object targetType = invoke(metadata, "targetType");
            String owner = targetType instanceof Class ? ((Class<?>) targetType).getName() : null;
            String configKey = string(invoke(metadata, "configKey"));
            String method = methodFromConfigKey(configKey);
            Object declaredTemplate = invoke(metadata, "template");
            String route = string(declaredTemplate == null ? null : invoke(declaredTemplate, "url"));
            record.setFrameworkOwner(owner);
            record.setFrameworkMethod(method);
            record.setFrameworkRouteTemplate(route);
            if (owner != null) {
                SourceAnchor anchor = new SourceAnchor();
                anchor.setRole(SourceAnchorRole.FRAMEWORK_OWNER);
                anchor.setProvenance(SourceAnchorProvenance.FEIGN_METADATA);
                anchor.setClassName(owner);
                anchor.setMethodName(method);
                anchor.setDescriptor(configKey);
                anchor.setFileName(owner.substring(owner.lastIndexOf('.') + 1) + ".java");
                anchor.setConfidence(0.98);
                anchor.setSelectionReason("Feign MethodMetadata owns this outbound request");
                SourceAnchorSet anchors = record.getSourceAnchors();
                if (anchors == null) anchors = SourceAnchorSet.empty();
                anchors.add(anchor);
                record.setSourceAnchors(anchors);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Feign metadata APIs differ by version; URL capture still works when metadata is unavailable.
        }
    }

    private Object invoke(Object target, String method) throws ReflectiveOperationException {
        Method candidate = target.getClass().getMethod(method);
        if (!candidate.isAccessible()) candidate.setAccessible(true);
        return candidate.invoke(target);
    }

    private String methodFromConfigKey(String key) {
        if (key == null) return null;
        int hash = key.indexOf('#');
        int open = key.indexOf('(', hash + 1);
        return hash >= 0 ? key.substring(hash + 1, open > hash ? open : key.length()) : key;
    }

    private String string(Object value) { return value == null ? null : String.valueOf(value); }

    private void finish(CaptureService collector, CaptureRecord record, int status, long start,
                        boolean success, Throwable error) {
        try {
            HttpCaptureMetadata.status(record, status);
            collector.finish(record, start, success, error);
        } catch (Throwable ignored) { collector.captureFailed("http.feign");}
    }
}
