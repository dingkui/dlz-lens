package com.dlz.lens.starter.web;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.client.context.LensLogContext;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Web 请求追踪 Filter
 * 为每个 HTTP 请求创建 RuntimeTraceContext 并绑定到 ThreadLocal，请求结束后清除
 * 支持从已有 traceId header（透传自网关/SkyWalking）复用
 */
public class WebTraceFilter extends OncePerRequestFilter {
    private static final String HEADER_TRACE_ID = "X-Trace-Id";
    private static final String TRACE_ID_ATTRIBUTE = "dlz-trace-id";
    private static final String STORY_ID_ATTRIBUTE = "dlz-story-instance-id";
    private static final String HEADER_STORY_ID = "X-DLZ-Story-Id";
    private static final String VALID_TRACE_ID = "[A-Za-z0-9_-]{8,64}";
    private final String consolePath;
    private final ClientCaptureRuntime collector;

    public WebTraceFilter(String consolePath, ClientCaptureRuntime collector) {
        String normalized = consolePath == null || consolePath.trim().isEmpty() ? "/lens" : consolePath.trim();
        this.consolePath = normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
        this.collector = collector;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath + "/"))
            path = path.substring(contextPath.length());

        // 跳过静态资源和控制台本身的请求
        if (path.equals(consolePath) || path.startsWith(consolePath + "/")
                || path.endsWith(".html")
                || path.endsWith(".css")
                || path.endsWith(".js")
                || path.endsWith(".ico")
                || path.endsWith(".png")
                || path.startsWith("/actuator/")) {
            filterChain.doFilter(request, response);
            return;
        }

        // 复用已有 traceId 或新建
        String traceId = request.getHeader(HEADER_TRACE_ID);
        RuntimeTraceContext ctx;
        if (traceId != null && traceId.matches(VALID_TRACE_ID)) {
            ctx = new RuntimeTraceContext(traceId);
        } else {
            ctx = new RuntimeTraceContext();
        }

        String query = request.getQueryString();
        ctx.setRequestUrl(query == null ? path : path + "?" + query);
        ctx.setRequestMethod(request.getMethod());

        RuntimeTraceContext.bind(ctx);
        LensLogContext.put(ctx.getTraceId());
        Throwable failure = null;
        try {
            request.setAttribute(TRACE_ID_ATTRIBUTE, ctx.getTraceId());
            request.setAttribute(STORY_ID_ATTRIBUTE, ctx.getStoryInstanceId());
            response.setHeader(HEADER_TRACE_ID, ctx.getTraceId());
            response.setHeader(HEADER_STORY_ID, ctx.getStoryInstanceId());
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            int status = response.getStatus();
            if (failure != null && status < 400) status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            collector.completeTrace(ctx, status, failure);
            RuntimeTraceContext.unbind();
            LensLogContext.clear();
        }
    }
}
