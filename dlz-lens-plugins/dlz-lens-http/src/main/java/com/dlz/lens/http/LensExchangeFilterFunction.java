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
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WebClient 采集过滤器（ExchangeFilterFunction）- 记录 HTTP 调用的方法/URL/耗时/状态码/成功失败
 * <p>跨应用透传：把当前 {@link TraceContext} 的 traceId 写入 {@code X-Trace-Id} 请求头。</p>
 * <p>耗时按响应头到达（ClientResponse 产生）计算，collector 不可用时零开销直通。</p>
 */
public class LensExchangeFilterFunction implements ExchangeFilterFunction {

    private static final Logger log = LoggerFactory.getLogger(LensExchangeFilterFunction.class);
    private static final String HEADER_TRACE_ID = "X-Trace-Id";

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public LensExchangeFilterFunction(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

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
                        // The integer API has the same JVM signature in Spring 5 and 6.
                        // statusCode() changed its return type in Spring 6.
                        int status = response.rawStatusCode();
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
}
