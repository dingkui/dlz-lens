package com.dlz.lens.http;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.context.RuntimeTraceContext;
import feign.Client;
import feign.Response;
import feign.Feign;
import feign.Param;
import feign.RequestLine;
import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class HttpClientStoryTest {

    interface InventoryApi {
        @RequestLine("GET /items/{id}")
        void get(@Param("id") long id);
    }

    private final FakeCollector collector = new FakeCollector();
    private final ObjectProvider<RecordingRuntime> provider = provider(collector);

    @Test
    void okhttpPropagatesTraceAndRecordsErrorStatus() throws Exception {
        Request request = new Request.Builder().url("http://localhost/orders").build();
        TestChain chain = new TestChain(request, 500);
        RuntimeTraceContext.bind(new RuntimeTraceContext("okhttp-story"));
        try {
            new LensOkHttpInterceptor(provider).intercept(chain);
        } finally {
            RuntimeTraceContext.unbind();
        }

        assertEquals("okhttp-story", chain.outgoing.header("X-Trace-Id"));
        assertFalse(collector.records.get(0).isSuccess());
        assertEquals(500, collector.records.get(0).getHttpDetails().getStatusCode());
    }

    @Test
    void webClientPropagatesTraceAndRecordsErrorStatus() {
        AtomicReference<ClientRequest> outgoing = new AtomicReference<>();
        ClientRequest request = ClientRequest.create(org.springframework.http.HttpMethod.GET,
                java.net.URI.create("http://localhost/orders")).build();
        RuntimeTraceContext.bind(new RuntimeTraceContext("webclient-story"));
        try {
            new LensExchangeFilterFunction(provider).filter(request, sent -> {
                outgoing.set(sent);
                return Mono.just(ClientResponse.create(HttpStatus.BAD_GATEWAY).build());
            }).block();
        } finally {
            RuntimeTraceContext.unbind();
        }

        assertEquals("webclient-story", outgoing.get().headers().getFirst("X-Trace-Id"));
        assertFalse(collector.records.get(0).isSuccess());
        assertEquals(502, collector.records.get(0).getHttpDetails().getStatusCode());
    }

    @Test
    void webClientRecordsNonStandardStatusWithoutResolvingHttpStatusEnum() {
        ClientRequest request = ClientRequest.create(org.springframework.http.HttpMethod.GET,
                java.net.URI.create("http://localhost/orders")).build();
        ClientResponse expected = ClientResponse.create(HttpStatus.OK).rawStatusCode(599).build();

        ClientResponse response = new LensExchangeFilterFunction(provider)
                .filter(request, ignored -> Mono.just(expected)).block();

        assertSame(expected, response);
        assertEquals(1, collector.records.size());
        assertFalse(collector.records.get(0).isSuccess());
        assertEquals(599, collector.records.get(0).getHttpDetails().getStatusCode());
    }

    @Test
    void feignPropagatesTraceAndRecordsErrorStatus() throws Exception {
        AtomicReference<feign.Request> outgoing = new AtomicReference<>();
        Client delegate = (request, options) -> {
            outgoing.set(request);
            return Response.builder().request(request).status(404).reason("Not Found")
                    .headers(Collections.emptyMap()).build();
        };
        feign.Request request = feign.Request.create(feign.Request.HttpMethod.GET,
                "http://localhost/orders", Collections.emptyMap(), null, StandardCharsets.UTF_8);

        RuntimeTraceContext.bind(new RuntimeTraceContext("feign-story"));
        try {
            new LensFeignClient(delegate, provider).execute(request, new feign.Request.Options());
        } finally {
            RuntimeTraceContext.unbind();
        }

        assertEquals(Collections.singletonList("feign-story"),
                outgoing.get().headers().get("X-Trace-Id"));
        assertFalse(collector.records.get(0).isSuccess());
        assertEquals(404, collector.records.get(0).getHttpDetails().getStatusCode());
    }

    @Test
    void beanPostProcessorsDoNotDoubleWrapClients() {
        OkHttpClientBeanPostProcessor okhttp = new OkHttpClientBeanPostProcessor(provider);
        Object firstOkhttp = okhttp.postProcessAfterInitialization(new OkHttpClient(), "client");
        Object secondOkhttp = okhttp.postProcessAfterInitialization(firstOkhttp, "client");
        assertEquals(1, ((OkHttpClient) secondOkhttp).interceptors().stream()
                .filter(LensOkHttpInterceptor.class::isInstance).count());

        Client delegate = (request, options) -> null;
        FeignClientBeanPostProcessor feign = new FeignClientBeanPostProcessor(provider);
        Object firstFeign = feign.postProcessAfterInitialization(delegate, "client");
        Object secondFeign = feign.postProcessAfterInitialization(firstFeign, "client");
        assertInstanceOf(LensFeignClient.class, secondFeign);
        assertEquals(firstFeign, secondFeign);
    }

    @Test
    void feignMethodMetadataBecomesFrameworkOwnerAndRouteTemplate() {
        Client delegate = (request, options) -> Response.builder().request(request).status(204)
                .reason("No Content").headers(Collections.emptyMap()).build();
        InventoryApi api = Feign.builder().client(new LensFeignClient(delegate, provider))
                .target(InventoryApi.class, "http://inventory");
        api.get(42);

        assertEquals(InventoryApi.class.getName(), collector.records.get(0).getFrameworkOwner());
        assertEquals("get", collector.records.get(0).getFrameworkMethod());
        assertEquals("/items/{id}", collector.records.get(0).getFrameworkRouteTemplate());
        assertNotNull(collector.records.get(0).getSourceAnchors());
    }

    @Test
    void feignDoesNotReadOrReplaceStreamingResponseAndRetainsMetadata() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        ByteArrayInputStream body = new ByteArrayInputStream("payload".getBytes(StandardCharsets.UTF_8)) {
            @Override public synchronized int read() { reads.incrementAndGet(); return super.read(); }
            @Override public synchronized int read(byte[] buffer, int offset, int length) { reads.incrementAndGet(); return super.read(buffer, offset, length); }
        };
        AtomicReference<Response> expected = new AtomicReference<>();
        Client delegate = (request, options) -> {
            Response result = Response.builder().request(request).status(200).reason("OK")
                    .headers(Collections.singletonMap("Content-Length", Collections.singletonList("7"))).body(body, 7).build();
            expected.set(result);
            return result;
        };
        feign.Request request = feign.Request.create(feign.Request.HttpMethod.POST, "http://localhost/orders",
                Collections.singletonMap("Authorization", Collections.singletonList("Bearer secret")), "request".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        Response result = new LensFeignClient(delegate, provider).execute(request, new feign.Request.Options());
        assertSame(expected.get(), result);
        assertEquals(0, reads.get());
        assertEquals(7, collector.records.get(0).getHttpDetails().getRequestBodyBytes());
        assertEquals(7, collector.records.get(0).getHttpDetails().getResponseBodyBytes());
        assertFalse(collector.records.get(0).getHttpDetails().getRequestHeaders().containsKey("authorization"));
        assertEquals('p', result.body().asInputStream().read());
    }

    @Test
    void webClientDoesNotSubscribeToStreamingBody() {
        AtomicInteger subscriptions = new AtomicInteger();
        ClientResponse expected = ClientResponse.create(HttpStatus.OK).header("Content-Length", "7")
                .body(reactor.core.publisher.Flux.defer(() -> {
                    subscriptions.incrementAndGet();
                    return reactor.core.publisher.Flux.just(new org.springframework.core.io.buffer.DefaultDataBufferFactory()
                            .wrap("payload".getBytes(StandardCharsets.UTF_8)));
                })).build();
        ClientRequest request = ClientRequest.create(org.springframework.http.HttpMethod.GET, java.net.URI.create("http://localhost/orders"))
                .header("Authorization", "Bearer secret").build();
        ClientResponse result = new LensExchangeFilterFunction(provider).filter(request, ignored -> Mono.just(expected)).block();
        assertSame(expected, result);
        assertEquals(0, subscriptions.get());
        assertEquals(7, collector.records.get(0).getHttpDetails().getResponseBodyBytes());
        assertFalse(collector.records.get(0).getHttpDetails().getRequestHeaders().containsKey("authorization"));
        assertEquals("payload", result.bodyToMono(String.class).block());
        assertEquals(1, subscriptions.get());
    }

    @Test
    void okhttpPreservesResponseBodyAndUsesStatusInsteadOfRows() throws Exception {
        TestChain chain = new TestChain(new Request.Builder().url("http://localhost/orders")
                .header("Authorization", "Bearer secret").build(), 200);
        okhttp3.Response result = new LensOkHttpInterceptor(provider).intercept(chain);
        assertEquals("payload", result.body().string());
        assertEquals(-1, collector.records.get(0).getAffectedRows());
        assertEquals(200, collector.records.get(0).getHttpDetails().getStatusCode());
        assertEquals(7, collector.records.get(0).getHttpDetails().getResponseBodyBytes());
        assertFalse(collector.records.get(0).getHttpDetails().getRequestHeaders().containsKey("authorization"));
    }

    private static ObjectProvider<RecordingRuntime> provider(FakeCollector collector) {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerSingleton("collector", collector);
        return factory.getBeanProvider(RecordingRuntime.class);
    }

    private static final class TestChain implements Interceptor.Chain {
        private final Request original;
        private final int status;
        private Request outgoing;

        private TestChain(Request original, int status) {
            this.original = original;
            this.status = status;
        }

        @Override public Request request() { return original; }
        @Override public okhttp3.Response proceed(Request request) {
            this.outgoing = request;
            return new okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(status).message("test").header("Content-Length", "7")
                    .body(okhttp3.ResponseBody.create("payload", okhttp3.MediaType.parse("text/plain"))).build();
        }
        @Override public Connection connection() { return null; }
        @Override public Call call() { return null; }
        @Override public int connectTimeoutMillis() { return 1000; }
        @Override public Interceptor.Chain withConnectTimeout(int timeout, TimeUnit unit) { return this; }
        @Override public int readTimeoutMillis() { return 1000; }
        @Override public Interceptor.Chain withReadTimeout(int timeout, TimeUnit unit) { return this; }
        @Override public int writeTimeoutMillis() { return 1000; }
        @Override public Interceptor.Chain withWriteTimeout(int timeout, TimeUnit unit) { return this; }
    }
}
