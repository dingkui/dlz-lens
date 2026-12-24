package com.dlz.lens.admin.ws;

import com.dlz.lens.admin.ingestion.SqlEventListener;
import com.dlz.lens.admin.model.SqlRecord;

import java.util.HashMap;
import java.util.Map;

/**
 * SQL 事件监听器 - 收到 SqlRecord 后通过 WebSocket 广播给前端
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
