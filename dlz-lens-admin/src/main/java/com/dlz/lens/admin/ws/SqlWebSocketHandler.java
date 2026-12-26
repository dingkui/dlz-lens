package com.dlz.lens.admin.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SQL 事件 WebSocket 处理器：向前端实时推送 SQL/IO 事件与状态。
 *
 * <p>维护在线连接、处理客户端文本消息（如订阅/过滤）、关闭时清理；broadcast 向所有在线会话广播消息；通过登录会话鉴权。</p>
 */
@Slf4j
public class SqlWebSocketHandler extends TextWebSocketHandler {

    private final List<WebSocketSession> sessions = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
/**
 * WebSocket 连接建立：登记会话并记录在线连接数。
 */
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(session);
        log.debug("[dlz-lens] WS connected: {}", session.getId());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        log.debug("[dlz-lens] WS disconnected: {}", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // 可处理前端消息（如暂停/恢复/过滤）
    }

    /**
     * 向所有连接的客户端广播消息
     */
    public void broadcast(Object data) {
        if (sessions.isEmpty()) return;
        try {
            String json = objectMapper.writeValueAsString(data);
            TextMessage msg = new TextMessage(json);
            for (WebSocketSession session : sessions) {
                if (session.isOpen()) {
                    try {
                        synchronized (session) {
                            session.sendMessage(msg);
                        }
                    } catch (IOException e) {
                        log.debug("[dlz-lens] WS send failed: {}", e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[dlz-lens] WS broadcast error: {}", e.getMessage());
        }
    }

    public void disconnect(String sessionId) {
        for(var session:sessions) if(sessionId==null || sessionId.equals(session.getAttributes().get("lens.session"))) {
            sessions.remove(session);
            try {session.close(CloseStatus.POLICY_VIOLATION);} catch(IOException ignored) {}
        }
    }

    public int getConnectedCount() {
        return sessions.size();
    }
}
