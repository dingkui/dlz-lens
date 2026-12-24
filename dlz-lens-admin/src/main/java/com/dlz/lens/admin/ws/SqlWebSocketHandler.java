package com.dlz.lens.admin.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * WebSocket Handler - 向前端实时推送 SQL 事件
 */
public class SqlWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(SqlWebSocketHandler.class);
    private final List<WebSocketSession> sessions = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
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

    public int getConnectedCount() {
        return sessions.size();
    }
}
