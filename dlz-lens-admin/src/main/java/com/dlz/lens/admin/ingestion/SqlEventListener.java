package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.model.SqlRecord;

/** SQL/IO 事件监听器 console 模块实现此接口，推送到 WebSocket/持久化 可以注册多个监听器 */
public interface SqlEventListener {

    /** 当一条 IO 操作完成时回调（在异步消费线程中调用） */
    void onEvent(SqlRecord record);
}
