package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.model.SqlRecord;

/**
 * SQL/IO 事件监听器：接收已处理的事实事件，供 WebSocket 推送、持久化等扩展实现；可注册多个监听器。
 */
public interface SqlEventListener {

    /** 当一条 IO 操作完成时回调（在异步消费线程中调用） */
    void onEvent(SqlRecord record);
}
