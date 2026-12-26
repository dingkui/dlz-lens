package com.dlz.lens.admin.security;

import com.dlz.lens.admin.config.LensAdminProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Console 安全过滤器（OncePerRequestFilter）：为页面/API 添加安全响应头，并统一保护 REST API、Agent 接收端点与 MCP 端点。
 *
 * <p>保护策略：</p>
 * <ul>
 * <li>Agent 接收端点使用独立 Bearer Token（常量时间比较）；</li>
 * <li>MCP 使用独立 token（写入工具区分 writer token），并校验收到的协议版本与 JSON Content-Type；</li>
 * <li>浏览器/非 GET 请求校验 Origin/Referer 同源，防止 CSRF；</li>
 * <li>未认证 API 返回 401，越权返回 403，未配置令牌返回 503。</li>
 * </ul>
 */
public final class ConsoleSecurityFilter extends OncePerRequestFilter {

    private final String basePath;
    private final ConsoleAccessControl accessControl;
    private final Set<String> allowedOrigins;
    private final ConsoleSettings settings;
    private final String ingestionToken;
    private final String mcpToken;
    private final String writer;

    public ConsoleSecurityFilter(LensAdminProperties properties) {
        this(properties, "");
    }
    public ConsoleSecurityFilter(LensAdminProperties properties, String mcpToken) {
        this(properties,mcpToken,"");
    }
    public ConsoleSecurityFilter(LensAdminProperties properties,String mcpToken,String writer) {
        this.writer = writer;
        this.basePath = normalizePath(properties.getPath());
        this.accessControl = new ConsoleAccessControl(properties);
        this.allowedOrigins = new HashSet<>(Arrays.asList(properties.getAllowedOrigins()));
        this.settings=properties.settings();
        this.ingestionToken = properties.getIngestionToken();
        this.mcpToken = mcpToken;
    }

    @Override
/**
 * 统一过滤入口：添加安全响应头；按路径区分 MCP/Agent/浏览器 API 鉴权；校验令牌常量时间比较、Origin 同源与 MCP 协议/Content-Type；拒绝时输出对应 401/403/400/503。
 */
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        addSecurityHeaders(response);
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath + "/")) {
            path = path.substring(contextPath.length());
        }
        boolean writing = path.equals(basePath + "/mcp/knowledge")
                || (request.getHttpServletMapping()!=null && "lensKnowledge".equals(request.getHttpServletMapping().getServletName()));
        if (writing || path.equals(basePath + "/mcp") || (basePath + "/mcp").equals(request.getServletPath())) {
            if(!writing && !settings.mcp().enabled()) { writeError(response,503,"MCP disabled");return; }
            String mcpToken = writing ? writer : this.mcpToken;
            if (mcpToken == null || mcpToken.isBlank()) { writeError(response, 503, "MCP token is not configured"); return; }
            String auth = request.getHeader("Authorization");
            if (auth == null || !MessageDigest.isEqual(("Bearer " + mcpToken).getBytes(StandardCharsets.UTF_8), auth.getBytes(StandardCharsets.UTF_8))) {
                writeError(response, 401, "MCP authentication required"); return;
            }
            if (!isTrustedBrowserRequest(request)) { writeError(response, 403, "Origin rejected"); return; }
            String protocol = request.getHeader("MCP-Protocol-Version");
            if (protocol != null && !Set.of("2025-03-26", "2025-06-18").contains(protocol)) { writeError(response, 400, "Unsupported MCP protocol"); return; }
            if ("POST".equals(request.getMethod())) {
                if (request.getContentType() == null || !request.getContentType().toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
                    writeError(response, 415, "application/json required"); return;
                }
                byte[] bytes = request.getInputStream().readNBytes(32769);
                if (bytes.length > 32768) { writeError(response, 413, "MCP request exceeds 32 KB"); return; }
                final byte[] body = bytes;
                request = new jakarta.servlet.http.HttpServletRequestWrapper(request) {
                    @Override public java.io.BufferedReader getReader() {
                        return new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.ByteArrayInputStream(body), StandardCharsets.UTF_8));
                    }
                };
            }
            filterChain.doFilter(request, response); return;
        }
        if (path.equals(basePath + "/api/ingest/v1/heartbeat") || path.equals(basePath + "/api/ingest/v1/files") || path.equals(basePath + "/api/ingest/v1/events") || path.equals(basePath + "/api/ingest/v1/entries")) {
            if (!isAgentAuthorized(request)) {
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "agent authentication required");
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }
        if (path.startsWith(basePath + "/api/") && isUnsafeMethod(request.getMethod())
                && !isTrustedBrowserRequest(request)) {
            writeError(response, HttpServletResponse.SC_FORBIDDEN, "cross-site request rejected");
            return;
        }
        if (path.startsWith(basePath + "/api/") && !isPublicApi(path)
                && !accessControl.isAuthenticated(request.getSession(false))) {
            writeError(response, HttpServletResponse.SC_UNAUTHORIZED, "authentication required");
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean isPublicApi(String path) {
        return path.equals(basePath + "/api/login") || path.equals(basePath + "/api/auth-status");
    }

    private boolean isAgentAuthorized(HttpServletRequest request) {
        if (ingestionToken == null || ingestionToken.trim().isEmpty()) return false;
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) return false;
        return MessageDigest.isEqual(ingestionToken.getBytes(StandardCharsets.UTF_8),
                authorization.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8));
    }

    private void addSecurityHeaders(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Content-Security-Policy",
                "default-src 'self'; connect-src 'self' ws: wss:; img-src 'self' data:; "
                        + "style-src 'self' 'unsafe-inline'; script-src 'self'; "
                        + "object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
    }

    private boolean isUnsafeMethod(String method) {
        return !("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method) || "TRACE".equalsIgnoreCase(method));
    }

    private boolean isTrustedBrowserRequest(HttpServletRequest request) {
        if ("cross-site".equalsIgnoreCase(request.getHeader("Sec-Fetch-Site"))) return false;
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.trim().isEmpty()) return isTrustedOrigin(request, origin);
        String referer = request.getHeader("Referer");
        return referer == null || referer.trim().isEmpty() || isTrustedOrigin(request, referer);
    }

    private boolean isTrustedOrigin(HttpServletRequest request, String value) {
        try {
            URI uri = URI.create(value);
            int port = uri.getPort() >= 0 ? uri.getPort() : defaultPort(uri.getScheme());
            int requestPort = request.getServerPort() >= 0
                    ? request.getServerPort() : defaultPort(request.getScheme());
            boolean sameOrigin = request.getScheme().equalsIgnoreCase(uri.getScheme())
                    && request.getServerName().equalsIgnoreCase(uri.getHost())
                    && requestPort == port;
            if (sameOrigin) return true;
            String normalized = uri.getScheme() + "://" + uri.getHost()
                    + (port == defaultPort(uri.getScheme()) ? "" : ":" + port);
            return allowedOrigins.contains(normalized);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private int defaultPort(String scheme) {
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }

    private static String normalizePath(String path) {
        if (path == null || path.trim().isEmpty() || "/".equals(path.trim())) return "/lens";
        String normalized = path.trim();
        if (!normalized.startsWith("/")) normalized = "/" + normalized;
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }
}
