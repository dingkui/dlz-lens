package com.dlz.lens.admin.security;

import com.dlz.lens.admin.config.LensAdminProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 控制台安全测试：验证无凭据默认失败关闭（除非显式本地模式）、保护 API 并添加安全响应头、认证会话可访问受保护 API、即使已认证也拒绝跨站变更、仅专用 Agent 令牌可接收数据、WebSocket 握手需要已认证会话、上下文路径不能绕过认证或跨站变更保护。
 */
class ConsoleSecurityTest {

    @Test
    void failsClosedWithoutCredentialsUnlessExplicitlyLocal() {
        LensAdminProperties properties = new LensAdminProperties();
        assertThrows(IllegalStateException.class,
                () -> new ConsoleAccessControl(properties).validateConfiguration());

        properties.setInsecureLocalMode(true);
        assertDoesNotThrow(() -> new ConsoleAccessControl(properties).validateConfiguration());
    }

    @Test
    void protectsApiAndAddsSecurityHeaders() throws Exception {
        LensAdminProperties properties = credentials();
        ConsoleSecurityFilter filter = new ConsoleSecurityFilter(properties);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/lens/api/stats");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
        assertEquals("DENY", response.getHeader("X-Frame-Options"));
        assertNotNull(response.getHeader("Content-Security-Policy"));
    }

    @Test
    void authenticatedSessionCanReachProtectedApi() throws Exception {
        LensAdminProperties properties = credentials();
        ConsoleAccessControl access = new ConsoleAccessControl(properties);
        MockHttpSession session = new MockHttpSession();
        access.markAuthenticated(session);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/lens/api/stats");
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        new ConsoleSecurityFilter(properties).doFilter(request, response, chain);

        assertNotNull(chain.getRequest());
        assertEquals(200, response.getStatus());
    }

    @Test
    void rejectsCrossSiteMutationEvenWithAuthenticatedSession() throws Exception {
        LensAdminProperties properties = credentials();
        MockHttpSession session = new MockHttpSession();
        new ConsoleAccessControl(properties).markAuthenticated(session);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/lens/api/clear");
        request.setSession(session);
        request.addHeader("Origin", "https://attacker.example");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ConsoleSecurityFilter(properties).doFilter(request, response, new MockFilterChain());

        assertEquals(403, response.getStatus());
    }

    @Test
    void acceptsIngestionOnlyWithDedicatedAgentToken() throws Exception {
        LensAdminProperties properties = credentials();
        properties.setIngestionEnabled(true);
        properties.setIngestionToken("agent-secret");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/lens/api/ingest/v1/events");
        request.addHeader("Authorization", "Bearer agent-secret");
        MockFilterChain chain = new MockFilterChain();
        new ConsoleSecurityFilter(properties).doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
    }

    @Test
    void websocketHandshakeRequiresAuthenticatedSession() {
        LensAdminProperties properties = credentials();
        ConsoleWebSocketHandshakeInterceptor interceptor =
                new ConsoleWebSocketHandshakeInterceptor(properties);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/lens/ws");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.beforeHandshake(
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response),
                new TextWebSocketHandler(), new HashMap<>()));

        MockHttpSession session = new MockHttpSession();
        new ConsoleAccessControl(properties).markAuthenticated(session);
        request.setSession(session);
        assertTrue(interceptor.beforeHandshake(
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response),
                new TextWebSocketHandler(), new HashMap<>()));
    }

    private LensAdminProperties credentials() {
        LensAdminProperties properties = new LensAdminProperties();
        properties.setUsername("admin");
        properties.setPassword("strong-password");
        return properties;
    }
    @Test
    void contextPathDoesNotBypassAuthenticationOrCrossSiteMutationProtection() throws Exception {
        LensAdminProperties properties = credentials();
        MockHttpServletRequest read = new MockHttpServletRequest("GET", "/orders/lens/api/saved-stories");
        read.setContextPath("/orders"); MockHttpServletResponse readResponse = new MockHttpServletResponse();
        new ConsoleSecurityFilter(properties).doFilter(read, readResponse, new MockFilterChain());
        assertEquals(401, readResponse.getStatus());
        MockHttpSession session = new MockHttpSession(); new ConsoleAccessControl(properties).markAuthenticated(session);
        MockHttpServletRequest write = new MockHttpServletRequest("POST", "/orders/lens/api/saved-stories");
        write.setContextPath("/orders"); write.setSession(session); write.addHeader("Origin", "https://attacker.example");
        MockHttpServletResponse writeResponse = new MockHttpServletResponse();
        new ConsoleSecurityFilter(properties).doFilter(write, writeResponse, new MockFilterChain());
        assertEquals(403, writeResponse.getStatus());
    }
}
