package com.dlz.lens.starter.web;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.testing.RecordingRuntime.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.http.HttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Web 请求追踪过滤器测试：验证非法入站 traceId 被拒绝并完成请求故事、跳过配置的 Console 路径、上下文路径不把控制台轮询变成业务故事、相同入站分布式 trace 仍生成不同故事实例、无 IO 请求也保留脱敏异常原因并清理线程上下文。
 */
class WebTraceFilterTest {

    @Test
    void rejectsInvalidInboundTraceIdAndCompletesRequestStory() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        try {
            WebTraceFilter filter = new WebTraceFilter("/observability", collector);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/health");
            request.setQueryString("token=top-secret&verbose=true");
            request.addHeader("X-Trace-Id", "<script>");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response,
                    (req, res) -> ((HttpServletResponse) res).setStatus(503));

            assertNotEquals("<script>", response.getHeader("X-Trace-Id"));
            RecordedRequest trace = collector.getEvidence().getAllTraces().get(0);
            assertTrue(trace.isCompleted());
            assertEquals(503, trace.getHttpStatus());
            assertEquals("/api/health?token=[masked]&verbose=[masked]", trace.getRequestUrl());
            assertTrue(trace.isHasError());
        } finally {
            collector.stop();
        }
    }

    @Test
    void skipsConfiguredConsolePath() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        WebTraceFilter filter = new WebTraceFilter("/observability", collector);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/observability/api/stats");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertTrue(collector.getEvidence().getAllTraces().isEmpty());
    }
    @Test
    void contextPathDoesNotTurnConsolePollingIntoBusinessStories() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/observability/api/traces/search");
        request.setContextPath("/orders");
        new WebTraceFilter("/observability", collector).doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
        assertTrue(collector.getEvidence().getAllTraces().isEmpty());
    }

    @Test
    void sameInboundDistributedTraceCreatesDistinctStoryInstances() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        try {
            WebTraceFilter filter = new WebTraceFilter("/lens", collector);
            for (int i = 0; i < 2; i++) {
                MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders/" + i);
                request.addHeader("X-Trace-Id", "shared-distributed-trace");
                filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
            }
            java.util.List<RecordedRequest> traces = collector.getEvidence().getAllTraces();
            assertEquals(2, traces.size());
            assertEquals("shared-distributed-trace", traces.get(0).getDistributedTraceId());
            assertEquals("shared-distributed-trace", traces.get(1).getDistributedTraceId());
            assertNotEquals(traces.get(0).getStoryInstanceId(), traces.get(1).getStoryInstanceId());
        } finally {
            collector.stop();
        }
    }

    @Test
    void requestWithoutIoRetainsSanitizedExceptionCausesAndClearsThreadContext() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        try {
            WebTraceFilter filter = new WebTraceFilter("/lens", collector);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/failure");
            MockHttpServletResponse response = new MockHttpServletResponse();
            java.io.IOException failure = new java.io.IOException("token=secret", new IllegalStateException("Authorization: Bearer hidden"));
            assertSame(failure, assertThrows(java.io.IOException.class, () -> filter.doFilter(request, response, (req, res) -> { throw failure; })));
            RecordedRequest trace = collector.getEvidence().getAllTraces().get(0);
            assertTrue(trace.getRecords().isEmpty());
            assertEquals(500, trace.getHttpStatus());
            assertEquals(2, trace.getRequestExceptionDetails().size());
            assertFalse(trace.getRequestErrorMessage().contains("secret"));
            assertFalse(trace.getRequestExceptionDetails().get(1).getMessage().contains("hidden"));
            assertNull(com.dlz.lens.client.context.RuntimeTraceContext.get());
            assertNotNull(response.getHeader("X-DLZ-Story-Id"));
        } finally { collector.stop(); }
    }
}
