package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.model.RequestTrace;

/**
 * 链路终结监听器：在采集消费线程上，当排队中与已跟踪异步证据均到达截止条件、故事完成归档时触发。
 */
public interface TraceFinalizationListener {
    void onFinalized(RequestTrace trace);
}
