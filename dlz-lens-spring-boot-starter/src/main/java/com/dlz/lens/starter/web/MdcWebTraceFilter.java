package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.LensLogContext;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * 轻量 Web Trace 过滤器：校验入站 {@code X-Trace-Id}（合法格式则复用，否则生成新 ID），绑定最小 {@link RuntimeTraceContext} 并把 traceId 写入 MDC 与响应头；请求结束在 finally 中解除绑定并清理 MDC。不依赖 ClientCaptureRuntime。
 */
public class MdcWebTraceFilter extends OncePerRequestFilter {
    private static final String HEADER_TRACE_ID = "X-Trace-Id";
    private static final String VALID_TRACE_ID = "[A-Za-z0-9_-]{8,64}";
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String inbound = request.getHeader(HEADER_TRACE_ID);
        String traceId = inbound != null && inbound.matches(VALID_TRACE_ID) ? inbound : null;
        RuntimeTraceContext context = new RuntimeTraceContext(traceId);
        RuntimeTraceContext.bind(context);
        LensLogContext.put(context.getTraceId());
        response.setHeader(HEADER_TRACE_ID, context.getTraceId());
        try { chain.doFilter(request, response); }
        finally { RuntimeTraceContext.unbind(); LensLogContext.clear(); }
    }
}
