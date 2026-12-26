package com.dlz.lens.admin.security;

import com.dlz.lens.admin.config.LensAdminProperties;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

/**
 * WebSocket 握手拦截器：握手必须复用已经认证的 HTTP Session，未认证直接拒绝，避免单独实现一套 WS 鉴权。
 */
public final class ConsoleWebSocketHandshakeInterceptor implements HandshakeInterceptor {

    private final ConsoleAccessControl accessControl;

    public ConsoleWebSocketHandshakeInterceptor(LensAdminProperties properties) {
        this.accessControl = new ConsoleAccessControl(properties);
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (!(request instanceof ServletServerHttpRequest)) return false;
        HttpSession session = ((ServletServerHttpRequest) request).getServletRequest().getSession(false);
        if(session!=null) attributes.put("lens.session",session.getId());
        return accessControl.isAuthenticated(session);
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // no-op
    }
}
