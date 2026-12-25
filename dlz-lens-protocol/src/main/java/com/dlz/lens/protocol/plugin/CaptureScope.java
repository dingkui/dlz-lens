package com.dlz.lens.protocol.plugin;

import lombok.Getter;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 采集作用域：表示一次操作的采集生命周期，保证结束时只提交一次，且采集异常不影响业务结果。
 *
 * <p>用法（try-with-resources）：</p>
 * <pre>{@code
 * try (CaptureScope scope = service.begin(ExecuteType.SELECT, target)) {
 *     // ... 业务调用 ...
 * } catch (Throwable t) {
 *     scope.failed(t); // 在 catch 中记录业务异常
 *     throw t;
 * }
 * }</pre>
 * <p>close() 通过 {@link AtomicBoolean} 保证幂等（重复 close 只提交一次）；
 * 若 finish 过程抛异常会被捕获并上报 captureFailed("plugin")，不会向业务线程传播。</p>
 */
public final class CaptureScope implements AutoCloseable {
    /** 空作用域单例：service 与 record 均为 null，close() 无任何副作用 */
    private static final CaptureScope NOOP = new CaptureScope(null, null);

    /** 获取空作用域单例 */
    public static CaptureScope noop() {
        return NOOP;
    }

    /** 所属采集服务 */
    private final CaptureService service;
    /** 本次采集对应的记录（为 null 表示空作用域） */
    @Getter private final CaptureRecord record;
    /** 开始时间（System.nanoTime，纳秒），用于计算耗时 */
    private final long started = System.nanoTime();
    /** 是否已经结束，保证 close 幂等 */
    private final AtomicBoolean ended = new AtomicBoolean();
    /** 业务侧记录的失败异常 */
    private Throwable failure;

    /**
     * 构造作用域（一般通过 {@link CaptureService#begin} 获取，不直接 new）。
     *
     * @param service 采集服务
     * @param record  采集记录
     */
    public CaptureScope(CaptureService service, CaptureRecord record) {
        this.service = service;
        this.record = record;
    }

    /**
     * 记录本次操作的业务异常（应在 catch 中调用）。
     *
     * <p>仅在作用域尚未结束时生效；返回 this 便于链式调用。</p>
     *
     * @param failure 业务异常
     * @return 当前作用域
     */
    public CaptureScope failed(Throwable failure) {
        if (service != null && !ended.get()) this.failure = failure;
        return this;
    }

    /**
     * 结束采集并提交结果。幂等：仅首次调用执行提交。
     *
     * <p>提交过程异常会被吞掉，并尝试调用 captureFailed("plugin") 降级上报；
     * 降级调用自身的异常同样被忽略，确保不影响业务调用方。</p>
     */
    public void close() {
        if (!ended.compareAndSet(false, true) || service == null || record == null) return;
        try {
            service.finish(record, started, failure == null, failure);
        } catch (Throwable ignored) {
            try {
                service.captureFailed("plugin");
            } catch (Throwable suppressed) {
            }
        }
    }
}