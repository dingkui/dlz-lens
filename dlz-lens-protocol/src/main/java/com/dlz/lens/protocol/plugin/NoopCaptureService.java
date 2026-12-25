package com.dlz.lens.protocol.plugin;

import com.dlz.lens.protocol.model.ExecuteType;

/**
 * 空实现（No-op）采集服务：采集关闭时使用的安全占位实现。
 *
 * <p>保证在采集未启用时，所有调用都不会分配事件对象、不会启动任何资源，
 * 也不会抛出异常，从而把关闭状态的性能开销降到最低。</p>
 *
 * <p>用法：通过单例 {@link #INSTANCE} 使用。</p>
 */
public enum NoopCaptureService implements CaptureService {
    /** 全局唯一实例 */
    INSTANCE;

    /** 直接返回 null，不创建任何记录对象 */
    public CaptureRecord newRecord(ExecuteType type, String target, int skip) {
        return null;
    }

    /** 无操作：丢弃记录 */
    public void collect(CaptureRecord record) {}

    /** 无操作：忽略结束回调 */
    public void finish(CaptureRecord record, long start, boolean success, Throwable failure) {}

    /** 始终报告未启动 */
    public boolean isStarted() {
        return false;
    }

    /** 始终报告未启用采集 */
    public boolean isRecordCaptureEnabled(CaptureRecord record) {
        return false;
    }

    /** 始终报告不采集参数 */
    public boolean captureParameters() {
        return false;
    }

    /** 无操作：忽略失败上报 */
    public void captureFailed(String adapter) {}
}