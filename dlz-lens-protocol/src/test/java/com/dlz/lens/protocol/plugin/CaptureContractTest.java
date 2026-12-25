package com.dlz.lens.protocol.plugin;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.protocol.model.ExecuteType;

import org.junit.jupiter.api.Test;

/**
 * 采集契约测试：锁定 {@link CaptureScope}/{@link CaptureService}/{@link NoopCaptureService}
 * 的核心行为约定，防止后续改动破坏采集对业务的“透明性”。
 */
class CaptureContractTest {
    /**
     * 验证作用域只提交一次完成回调，并且能把原始业务异常原样传递给 finish；
     * 重复 close 不会重复提交。
     */
    @Test
    void scopeTerminatesOnceAndPassesOriginalFailure() {
        Probe probe = new Probe();
        Throwable original = new IllegalStateException("business");
        CaptureScope scope = probe.begin(ExecuteType.HTTP, "GET");
        scope.failed(original);
        scope.close();
        scope.close();
        assertEquals(1, probe.completions);
        assertSame(original, probe.failure);
        assertFalse(probe.success);
    }

    /**
     * 验证当 finish 内部抛出采集异常时，close() 不会把异常抛给业务，
     * 不会重复调用完成回调，且会通过 captureFailed 上报一次降级。
     */
    @Test
    void instrumentationFailureCannotEscapeCloseOrRetryCompletion() {
        Probe probe = new Probe();
        probe.throwOnFinish = true;
        CaptureScope scope = probe.begin(ExecuteType.SQL, "SELECT");
        assertDoesNotThrow(scope::close);
        assertDoesNotThrow(scope::close);
        assertEquals(1, probe.completions);
        assertEquals(1, probe.degraded);
    }

    /**
     * 验证关闭状态下的 {@link NoopCaptureService} 不产生任何事件对象，
     * 且所有调用均安全无异常。
     */
    @Test
    void disabledRuntimeProducesNoEvent() {
        CaptureService noop = NoopCaptureService.INSTANCE;
        assertSame(CaptureScope.noop(), noop.begin(ExecuteType.SQL, "SELECT"));
        assertNull(noop.newRecord(ExecuteType.SQL, "SELECT"));
        assertDoesNotThrow(
                () -> {
                    noop.collect(null);
                    noop.begin(ExecuteType.SQL, "SELECT").close();
                });
    }

    /**
     * 测试用探针实现：记录完成回调次数、是否成功、原始异常以及降级次数，
     * 并可配置在 finish 时抛异常以模拟采集故障。
     */
    static class Probe implements CaptureService {
        /** finish 被调用的累计次数 */
        int completions, degraded;
        /** 最近一次成功标记 */
        boolean success, throwOnFinish;
        /** 最近一次传入的原始异常 */
        Throwable failure;

        /** 创建一个空白采集记录 */
        public CaptureRecord newRecord(ExecuteType type, String target, int skip) {
            return new CaptureRecord();
        }

        /** 收集记录（测试中无操作） */
        public void collect(CaptureRecord record) {}

        /** 记录完成信息；若配置了 throwOnFinish 则抛出模拟的采集异常 */
        public void finish(CaptureRecord record, long start, boolean ok, Throwable original) {
            completions++;
            success = ok;
            failure = original;
            if (throwOnFinish) throw new IllegalStateException("capture");
        }

        /** 模拟采集服务已启动 */
        public boolean isStarted() {
            return true;
        }

        /** 模拟允许采集 */
        public boolean isRecordCaptureEnabled(CaptureRecord record) {
            return true;
        }

        /** 模拟不采集参数 */
        public boolean captureParameters() {
            return false;
        }

        /** 统计降级上报次数 */
        public void captureFailed(String id) {
            degraded++;
        }
    }
}