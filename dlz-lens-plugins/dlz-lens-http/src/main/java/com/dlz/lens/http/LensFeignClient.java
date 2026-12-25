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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.lang.reflect.Method;

/**
 * Feign 采集客户端包装器：包裹 {@link Client}，记录 HTTP 调用的方法、URL、耗时、状态码与成功/失败。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>装饰器模式：保留原始 {@link Client} 的请求执行语义，只在其前后做采集；</li>
 *   <li>跨应用透传：把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头；</li>
 *   <li>框架语义增强：通过反射读取 Feign 的 MethodMetadata（targetType / configKey / template），
 *       填充 {@code frameworkOwner/frameworkMethod/frameworkRouteTemplate}，并生成
 *       {@link SourceAnchorRole#FRAMEWORK_OWNER} 来源锚点；Feign 各版本 API 有差异，反射失败时优雅降级，不影响 URL 采集；</li>
 *   <li>通过 {@link ObjectProvider} 懒解析 collector，collector 不可用时零开销直通。</li>
 * </ul>
 */
@Slf4j
public class LensFeignClient implements Client {

    /** 跨应用 Trace 透传请求头名 */
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 被包装的真实 Feign 客户端 */
    private final Client delegate;
    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造包装器。
     *
     * @param delegate          真实 Feign Client
     * @param collectorProvider 采集服务提供者
     */
    public LensFeignClient(Client delegate, ObjectProvider<? extends CaptureService> collectorProvider) {
        this.delegate = delegate;
        this.collectorProvider = collectorProvider;
    }

    /**
     * 执行 Feign 请求：透传 traceId、采集元数据与框架来源，并原样返回响应或抛出原始异常。
     */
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

    /**
     * 创建采集记录：URL 截断到 2000 字符，数据源标记为 feign，并补充 Feign 框架元数据。
     */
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

    /**
     * 通过反射从 Feign 请求模板元数据中提取声明语义：
     * Feign 接口类（frameworkOwner）、方法名（frameworkMethod）、URL 模板（frameworkRouteTemplate），
     * 并添加置信度 0.98 的 FRAMEWORK_OWNER 来源锚点。
     * 任一反射步骤失败都静默忽略，保证仅 URL 采集仍然可用。
     */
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

    /**
     * 反射调用无参方法；必要时设置 accessible 以兼容非 public 实现类。
     */
    private Object invoke(Object target, String method) throws ReflectiveOperationException {
        Method candidate = target.getClass().getMethod(method);
        if (!candidate.isAccessible()) candidate.setAccessible(true);
        return candidate.invoke(target);
    }

    /**
     * 从 Feign configKey（形如 {@code com.Foo#bar(String)}）中提取方法名 {@code bar}。
     */
    private String methodFromConfigKey(String key) {
        if (key == null) return null;
        int hash = key.indexOf('#');
        int open = key.indexOf('(', hash + 1);
        return hash >= 0 ? key.substring(hash + 1, open > hash ? open : key.length()) : key;
    }

    /** 空值安全的字符串转换 */
    private String string(Object value) { return value == null ? null : String.valueOf(value); }

    /**
     * 结束采集并回填状态码；采集异常只上报降级，不影响业务。
     */
    private void finish(CaptureService collector, CaptureRecord record, int status, long start,
                        boolean success, Throwable error) {
        try {
            HttpCaptureMetadata.status(record, status);
            collector.finish(record, start, success, error);
        } catch (Throwable ignored) { collector.captureFailed("http.feign");}
    }
}