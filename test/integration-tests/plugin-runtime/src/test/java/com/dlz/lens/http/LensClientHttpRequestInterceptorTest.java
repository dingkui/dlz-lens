package com.dlz.lens.http;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * LensClientHttpRequestInterceptor 采集单元测试。
 */
class LensClientHttpRequestInterceptorTest {

    private final FakeCollector collector = new FakeCollector();
    private final ObjectProvider<RecordingRuntime> provider = provider(collector);

    private static ObjectProvider<RecordingRuntime> provider(FakeCollector collector) {
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerSingleton("collector", collector);
        return bf.getBeanProvider(RecordingRuntime.class);
    }

    private static HttpRequest request(String method, String url) {
        return new HttpRequest() {
            private final HttpHeaders headers = new HttpHeaders();
            @Override public HttpMethod getMethod() { return HttpMethod.valueOf(method); }
            @Override public String getMethodValue() { return method; }
            @Override public URI getURI() { return URI.create(url); }
            @Override public HttpHeaders getHeaders() { return headers; }
        };
    }

    private static ClientHttpResponse response(int status) {
        return new ClientHttpResponse() {
            @Override public int getRawStatusCode() { return status; }
            @Override public HttpStatus getStatusCode() { return HttpStatus.valueOf(status); }
            @Override public String getStatusText() { return HttpStatus.valueOf(status).getReasonPhrase(); }
            @Override public void close() {}
            @Override public InputStream getBody() { return new ByteArrayInputStream(new byte[0]); }
            @Override public HttpHeaders getHeaders() { return new HttpHeaders(); }
        };
    }

    @Test
    void successfulRequestRecorded() throws IOException {
        ClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);

        ClientHttpResponse resp = interceptor.intercept(
                request("GET", "http://localhost:8080/api/orders"), new byte[0],
                (req, body) -> response(200));

        assertEquals(200, resp.getRawStatusCode());
        assertEquals(1, collector.records.size());
        CaptureRecord r = collector.records.get(0);
        assertEquals(ExecuteType.HTTP, r.getType());
        assertEquals("HTTP", r.getOperationType());
        assertEquals("http", r.getDataSourceName());
        assertEquals("GET http://localhost:8080/api/orders", r.getSql());
        assertEquals("http://localhost:8080/api/orders", r.getRequestUrl());
        assertEquals("GET", r.getRequestMethod());
        assertEquals(200, r.getHttpDetails().getStatusCode());
        assertEquals(-1, r.getAffectedRows());
        assertTrue(r.isSuccess());
    }

    @Test
    void ioExceptionMarkedFailedAndPropagated() {
        ClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);

        IOException ex = assertThrows(IOException.class, () -> interceptor.intercept(
                request("GET", "http://localhost:8080/api/orders"), new byte[0],
                (req, body) -> { throw new IOException("conn refused"); }));

        assertEquals("conn refused", ex.getMessage());
        CaptureRecord r = collector.records.get(0);
        assertFalse(r.isSuccess());
        assertEquals("IOException", r.getErrorType());
        assertEquals("conn refused", r.getErrorMessage());
    }

    @Test
    void runtimeExceptionMarkedFailedAndPropagated() {
        ClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> interceptor.intercept(
                request("POST", "http://localhost:8080/api/orders"), new byte[0],
                (req, body) -> { throw new IllegalStateException("bad state"); }));

        assertEquals("bad state", ex.getMessage());
        CaptureRecord r = collector.records.get(0);
        assertFalse(r.isSuccess());
        assertEquals("IllegalStateException", r.getErrorType());
    }

    @Test
    void collectorNotStartedPassThroughWithoutRecord() throws IOException {
        collector.started = false;
        ClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);

        ClientHttpResponse resp = interceptor.intercept(
                request("GET", "http://localhost:8080/api/orders"), new byte[0],
                (req, body) -> response(200));

        assertNotNull(resp);
        assertTrue(collector.records.isEmpty());
    }

    @Test
    void longUrlTruncated() throws IOException {
        StringBuilder sb = new StringBuilder("http://localhost:8080/api?");
        for (int i = 0; i < 3000; i++) {
            sb.append('a');
        }
        ClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);

        interceptor.intercept(request("GET", sb.toString()), new byte[0], (req, body) -> response(200));

        CaptureRecord r = collector.records.get(0);
        assertEquals(2000, r.getRequestUrl().length());
        assertEquals(2004, r.getSql().length());
    }

    @Test
    void errorStatusIsFailedAndTraceHeaderIsPropagated() throws IOException {
        LensClientHttpRequestInterceptor interceptor = new LensClientHttpRequestInterceptor(provider);
        RuntimeTraceContext.bind(new RuntimeTraceContext("rest-story"));
        HttpRequest request = request("GET", "http://localhost:8080/failure");
        AtomicReference<String> propagatedTrace = new AtomicReference<>();
        try {
            interceptor.intercept(request, new byte[0], (req, body) -> {
                propagatedTrace.set(req.getHeaders().getFirst("X-Trace-Id"));
                return response(503);
            });
        } finally {
            RuntimeTraceContext.unbind();
        }

        assertEquals("rest-story", propagatedTrace.get());
        assertFalse(collector.records.get(0).isSuccess());
        assertEquals(503, collector.records.get(0).getHttpDetails().getStatusCode());
    }

    @Test
    void recordsMetadataWithoutReadingOrReplacingResponseBody() throws Exception {
        HttpRequest request = request("POST", "http://localhost/api/orders");
        request.getHeaders().set("Authorization", "Bearer very-secret");
        request.getHeaders().set("Cookie", "session=private");
        request.getHeaders().set("Content-Type", "application/json");
        byte[] payload = "{\"id\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        AtomicInteger bodyReads = new AtomicInteger();
        ClientHttpResponse expected = new ClientHttpResponse() {
            private final HttpHeaders headers = new HttpHeaders();
            { headers.setContentLength(7); headers.set("Content-Type", "text/plain"); headers.set("Set-Cookie", "secret=value"); }
            @Override public int getRawStatusCode() { return 200; }
            @Override public HttpStatus getStatusCode() { return HttpStatus.OK; }
            @Override public String getStatusText() { return "OK"; }
            @Override public void close() { }
            @Override public InputStream getBody() { bodyReads.incrementAndGet(); return new ByteArrayInputStream("payload".getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            @Override public HttpHeaders getHeaders() { return headers; }
        };
        ClientHttpResponse actual = new LensClientHttpRequestInterceptor(provider).intercept(request, payload, (req, body) -> {
            assertSame(payload, body);
            assertEquals("Bearer very-secret", req.getHeaders().getFirst("Authorization"));
            return expected;
        });
        assertSame(expected, actual);
        assertEquals(0, bodyReads.get());
        com.dlz.lens.protocol.model.HttpDetails details = collector.records.get(0).getHttpDetails();
        assertEquals(payload.length, details.getRequestBodyBytes());
        assertEquals(7, details.getResponseBodyBytes());
        assertEquals("RESPONSE_HEADERS", details.getDurationScope());
        assertFalse(details.getRequestHeaders().containsKey("authorization"));
        assertFalse(details.getRequestHeaders().containsKey("cookie"));
        assertFalse(details.getResponseHeaders().containsKey("set-cookie"));
        assertEquals('p', actual.getBody().read());
    }

    @Test
    void originalErrorIdentityAndCauseGraphArePreserved() {
        AssertionError original = new AssertionError("broken", new IOException("network cause"));
        AssertionError thrown = assertThrows(AssertionError.class, () -> new LensClientHttpRequestInterceptor(provider)
                .intercept(request("GET", "http://localhost/a"), new byte[0], (req, body) -> { throw original; }));
        assertSame(original, thrown);
        CaptureRecord record = collector.records.get(0);
        assertFalse(record.isSuccess());
        assertEquals(0, record.getHttpDetails().getStatusCode());
        assertEquals(2, record.getExceptionDetails().size());
        assertEquals(IOException.class.getName(), record.getExceptionDetails().get(1).getType());
    }
}
