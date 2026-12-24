package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.LensLogContext;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.springframework.web.filter.OncePerRequestFilter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Web trace filter for lightweight log-only mode; it has no ClientCaptureRuntime dependency. */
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
