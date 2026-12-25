package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WebClient 采集过滤器（ExchangeFilterFunction）：记录 HTTP 调用的方法、URL、耗时、状态码与成功/失败。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>跨应用透传：把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头；</li>
 *   <li>响应式语义：不在返回 Mono 时提前结束，而是在 {@code doOnNext / doOnError / doOnCancel} 中结束采集，
 *       用 {@link AtomicBoolean} 保证三个结束回调中最多只有一个生效；</li>
 *   <li>耗时按响应头到达（ClientResponse 产生）计算；取消时以 CancellationException 标记失败，但不改变取消状态；</li>
 *   <li>为兼容 Spring 5 / 6 / 7，通过反射读取整型状态码（见 {@link #statusCode(ClientResponse)}）；</li>
 *   <li>collector 不可用时零开销直通。</li>
 * </ul>
 */
@Slf4j
public class LensExchangeFilterFunction implements ExchangeFilterFunction {

    /** 跨应用 Trace 透传请求头名 */
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造过滤器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public LensExchangeFilterFunction(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * 过滤请求：注入 traceId，创建采集记录，并在响应/错误/取消时结束采集。
     */
    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        CaptureService collector;
        try { collector = collectorProvider.getIfAvailable(); }
        catch (Throwable unavailable) { return next.exchange(request); }
        if (collector == null || !collector.isStarted()) return next.exchange(request);
        ClientRequest outgoing = request;
        try {
        // 跨应用透传：带上当前请求的 traceId
        String traceId = CaptureContexts.currentTraceId();

        if (traceId != null && !traceId.isEmpty()) {
            outgoing = ClientRequest.from(request)
                    .header(HEADER_TRACE_ID, traceId)
                    .build();
        }


        } catch (Throwable failure) { collector.captureFailed("http.webclient"); }
        long start = System.nanoTime();
        CaptureRecord record;
        try {
            String method = outgoing.method().name();
            String url = outgoing.url().toString();
            if (url.length() > 2000) url = url.substring(0, 2000);
            record = collector.newRecord(ExecuteType.HTTP, method + " " + url, 4);
            record.setOperationType("HTTP");
            record.setRequestUrl(url);
            record.setRequestMethod(method);
            record.setDataSourceName("webclient");
            HttpCaptureMetadata.request(record, method, url, outgoing.headers(), -1);
        } catch (Throwable ignored) { collector.captureFailed("http.webclient");
            return next.exchange(outgoing);
        }
        AtomicBoolean completed = new AtomicBoolean();

        Mono<ClientResponse> exchange;
        try {
            exchange = next.exchange(outgoing);
        } catch (RuntimeException | Error error) {
            try {
                collector.finish(record, start, false, error);
            } catch (Throwable ignored) { collector.captureFailed("http.webclient");}
            throw error;
        }
        return exchange
                .doOnNext(response -> {
                    if (completed.compareAndSet(false, true)) try {
                        int status = statusCode(response);
                        try { HttpCaptureMetadata.response(record, status, response.headers().asHttpHeaders()); } catch (Throwable ignored) { collector.captureFailed("http.webclient"); }
                        collector.finish(record, start, status < 400, null);
                    } catch (Throwable ignored) { collector.captureFailed("http.webclient");}
                })
                .doOnError(error -> {
                    if (completed.compareAndSet(false, true)) try {
                        collector.finish(record, start, false, error);
                    } catch (Throwable ignored) { collector.captureFailed("http.webclient");}
                })
                .doOnCancel(() -> {
                    if (completed.compareAndSet(false, true)) try {
                        collector.finish(record, start, false,
                                new CancellationException("HTTP request cancelled"));
                    } catch (Throwable ignored) { collector.captureFailed("http.webclient");}
                });
    }

    /**
     * 通过反射读取响应状态码，兼容 Spring 5 / 6 / 7：
     * Spring 5/6 提供 {@code rawStatusCode()}（Spring 6 已标记弃用），Spring 7 将其移除并只保留
     * 返回 {@code HttpStatusCode} 的 {@code statusCode()}。反射调用避免共享插件按 Spring 5 编译后
     * 在 Spring 7 运行时出现方法缺失；读取失败时返回 0（未知）。
     */
    private static int statusCode(ClientResponse response) {
        try {
            return ((Number) ClientResponse.class.getMethod("rawStatusCode").invoke(response)).intValue();
        } catch (NoSuchMethodException missingRawStatusCode) {
            try {
                Object status = ClientResponse.class.getMethod("statusCode").invoke(response);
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
}