package com.dlz.lens.admin.ws;

import com.dlz.lens.admin.ingestion.SqlEventListener;
import com.dlz.lens.admin.model.SqlRecord;

import java.util.HashMap;
import java.util.Map;

/**
 * SQL 事件监听器实现：实现 {@link SqlEventListener}，收到事件后通过 {@link SqlWebSocketHandler} 广播给前端页面。
 */
public class WsSqlEventListener implements SqlEventListener {

    private final SqlWebSocketHandler wsHandler;

    public WsSqlEventListener(SqlWebSocketHandler wsHandler) {
        this.wsHandler = wsHandler;
    }

    @Override
    public void onEvent(SqlRecord record) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("type", "sql");
        msg.put("data", record);
        wsHandler.broadcast(msg);
    }
}
