package com.dlz.lens.protocol.plugin;

import com.dlz.lens.protocol.model.ExecuteType;

/**
 * 采集服务接口：非阻塞采集边界。
 *
 * <p>插件只依赖本接口进行事件采集，禁止直接访问传输层或查询存储，
 * 从而保证采集对业务透明且失败不影响业务。</p>
 *
 * <p>典型使用方式（推荐 try-with-resources）：</p>
 * <pre>{@code
 * try (CaptureScope scope = captureService.begin(ExecuteType.SELECT, target)) {
 *     // 执行业务/IO 操作
 * } catch (Throwable t) {
 *     scope.failed(t);
 *     throw t;
 * }
 * }</pre>
 * <p>默认方法提供了容错封装：任何采集侧异常都会被吞掉并降级为空操作。</p>
 */
public interface CaptureService {
    /**
     * 开始一次采集：服务已启动时创建记录与作用域，否则返回空作用域。
     *
     * <p>内部捕获所有 Throwable，采集故障不会影响业务调用。</p>
     *
     * @param type   执行类型
     * @param target 采集目标（如 SQL 前缀、URL 等，用于标识/过滤）
     * @return 采集作用域，close() 时提交完成信息
     */
    default CaptureScope begin(ExecuteType type, String target) {
        try {
            return isStarted()
                    ? new CaptureScope(this, newRecord(type, target))
                    : CaptureScope.noop();
        } catch (Throwable ignored) {
            return CaptureScope.noop();
        }
    }

    /**
     * 创建一条采集记录。
     *
     * @param type        执行类型
     * @param target      采集目标
     * @param skipDepth   构造调用栈时需要跳过的栈帧深度（用于跳过采集框架自身栈帧）
     * @return 新建的采集记录，无法创建时可为 null
     */
    CaptureRecord newRecord(ExecuteType type, String target, int skipDepth);

    /**
     * 重载：以默认跳过深度 2 创建记录（默认跳过本方法及直接调用方两层）。
     */
    default CaptureRecord newRecord(ExecuteType type, String target) {
        return newRecord(type, target, 2);
    }

    /**
     * 收集一条已完成的记录（进入采集队列）。
     *
     * @param record 采集记录
     */
    void collect(CaptureRecord record);

    /**
     * 收集记录的别名，语义与 {@link #collect(CaptureRecord)} 一致。
     */
    default void record(CaptureRecord record) {
        collect(record);
    }

    /**
     * 结束一次采集并提交结果。
     *
     * @param record       采集记录
     * @param startedNanos 开始时的纳秒时间戳（System.nanoTime）
     * @param success      是否成功
     * @param failure      失败时的异常，成功时为 null
     */
    void finish(CaptureRecord record, long startedNanos, boolean success, Throwable failure);

    /** 采集服务是否已启动 */
    boolean isStarted();

    /** 该记录是否允许采集（用于采样/过滤决策） */
    boolean isRecordCaptureEnabled(CaptureRecord record);

    /** 是否允许采集参数值 */
    boolean captureParameters();

    /**
     * 上报某个适配器的采集失败，用于触发降级保护。
     *
     * @param adapter 适配器标识
     */
    void captureFailed(String adapter);

    /**
     * 解析源码位置（默认返回 null，由运行时实现覆盖）。
     *
     * @param className 类名
     * @param fileName  文件名
     * @return 解析结果，不支持时返回 null
     */
    default String resolveSource(String className, String fileName) {
        return null;
    }
}