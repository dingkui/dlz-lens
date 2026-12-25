package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.LensLogContext;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 轻量 MDC 过滤器测试：验证合法 traceId 绑定到 MDC 并在请求后清理、非法入站 traceId 被替换。
 */
class MdcWebTraceFilterTest {

    @Test
    void bindsValidatedTraceIdToMdcAndClearsItAfterRequest() throws Exception {
        MdcWebTraceFilter filter = new MdcWebTraceFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader("X-Trace-Id", "trace-12345678");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            assertEquals("trace-12345678", LensLogContext.currentTraceId());
            assertEquals("trace-12345678", RuntimeTraceContext.currentTraceId());
        });

        assertEquals("trace-12345678", response.getHeader("X-Trace-Id"));
        assertNull(LensLogContext.currentTraceId());
        assertNull(RuntimeTraceContext.get());
    }

    @Test
    void replacesInvalidInboundTraceId() throws Exception {
        MdcWebTraceFilter filter = new MdcWebTraceFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader("X-Trace-Id", "<invalid>");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertFalse("<invalid>".equals(response.getHeader("X-Trace-Id")));
    }
}
