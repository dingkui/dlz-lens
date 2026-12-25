package com.dlz.lens.client.api;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * 手动埋点工具（可选能力）：在业务代码中显式记录业务步骤，自动适配器不需要调用本 API。
 *
 * <p>用途：把关键业务阶段（如“下单校验”“库存扣减”）作为 {@code ExecuteType.METHOD} 且
 * {@code operationType=BUSINESS_STEP} 的事件加入当前故事，便于故事回放时展示业务步骤与耗时。</p>
 *
 * <p>用法（推荐 try-with-resources）：</p>
 * <pre>{@code
 * try (LensTools.Step step = lensTools.step("order.validate")) {
 *     step.attribute("channel", "APP"); // 仅允许安全标识符，敏感键会被忽略
 *     // ... 业务逻辑 ...
 * }
 * }</pre>
 *
 * <p>设计约束：</p>
 * <ul>
 *   <li>未运行、无活动请求上下文或名称不合法时返回 {@link Step#NOOP}，不产生事件；</li>
 *   <li>步骤名与属性值限制为 {@code [A-Za-z0-9_.:-]{1,64}}，属性键过滤 token/password/secret 等敏感词，
 *       属性最多 16 个，避免把凭据或个人信息写入事件；</li>
 *   <li>所有采集异常被吞掉并上报 {@code captureFailed("manual")}，不影响业务。</li>
 * </ul>
 */
public final class LensTools {
    /** 懒获取 client 采集运行时的提供者 */
    private final Supplier<ClientCaptureRuntime> collectors;

    /**
     * 构造手动埋点工具。
     *
     * @param collectors 采集运行时提供者（可为 null）
     */
    public LensTools(Supplier<ClientCaptureRuntime> collectors) { this.collectors = collectors; }

    /** 创建空实现：所有步骤均为空操作，适用于未启用采集的场景 */
    public static LensTools noop() { return new LensTools(() -> null); }

    /** 获取当前活动的采集运行时；未启动或异常时返回 null */
    private ClientCaptureRuntime active() {
        try { ClientCaptureRuntime c = collectors.get(); return c != null && c.isStarted() ? c : null; }
        catch (Throwable ignored) { return null; }
    }

    /**
     * 开始一个业务步骤。
     *
     * <p>使用稳定、低基数的步骤名和分类属性，切勿传入凭据或个人数据。
     * 名称必须匹配 {@code [A-Za-z0-9_.:-]{1,64}}；未启用或不在请求上下文时返回 NOOP。</p>
     *
     * @param name 步骤名
     * @return 可关闭的步骤句柄
     */
    public Step step(String name) {
        ClientCaptureRuntime c = active();
        if (c == null || RuntimeTraceContext.get() == null || !label(name)) return Step.NOOP;
        try {
            CaptureRecord record = c.newRecord(ExecuteType.METHOD, name, 2);
            record.setOperationType("BUSINESS_STEP");
            return new Step(c, record, System.nanoTime());
        } catch (Throwable failure) { c.captureFailed("manual"); return Step.NOOP; }
    }

    /**
     * 包装 Runnable：自动传递当前追踪上下文，保证异步执行时步骤/事件仍能关联到原故事。
     * 未启用或包装失败时返回原任务。
     */
    public Runnable wrap(Runnable task) {
        if (active() == null) return task;
        try { return RuntimeTraceContext.wrap(task); } catch (Throwable ignored) { return task; }
    }

    /** 校验标签/名称：仅允许字母、数字、下划线、点、冒号、短横线，长度 1~64 */
    private static boolean label(String value) { return value != null && value.matches("[A-Za-z0-9_.:-]{1,64}"); }

    /**
     * 业务步骤句柄：记录步骤耗时与失败，实现 AutoCloseable 支持自动结束。
     * 每个步骤只提交一次（closed 状态保护），采集异常不影响业务。
     */
    public static final class Step implements AutoCloseable {
        /** 空步骤单例 */
        private static final Step NOOP = new Step(null, null, 0);
        /** 采集运行时 */
        private final ClientCaptureRuntime collector;
        /** 步骤记录（null 表示空步骤） */
        private final CaptureRecord record;
        /** 步骤开始时间（System.nanoTime） */
        private final long started;
        /** 业务侧声明的失败异常 */
        private Throwable failure;
        /** 是否已结束 */
        private boolean closed;

        private Step(ClientCaptureRuntime collector, CaptureRecord record, long started) { this.collector = collector; this.record = record; this.started = started; }

        /**
         * 添加分类属性（以 {@code key=value} 标签形式保存）。
         * 键和值必须通过名称校验；含 token/password/secret/credential/authorization/cookie 的键会被忽略；
         * 最多保存 16 个属性。
         *
         * @param key   属性键
         * @param value 属性值
         * @return 当前步骤（支持链式调用）
         */
        public Step attribute(String key, String value) {
            if (record == null || closed || !label(key) || !label(value)) return this;
            if (key.toLowerCase(Locale.ROOT).matches(".*(token|password|secret|credential|authorization|cookie).*")) return this;
            try {
                List<String> tags = record.getTags(); if (tags == null) { tags = new ArrayList<>(); record.setTags(tags); }
                if (tags.size() < 16) tags.add(key + "=" + value);
            } catch (Throwable ignored) { collector.captureFailed("manual"); }
            return this;
        }

        /** 标记步骤失败并记录原始异常；在 catch 中调用，异常仍由业务侧抛出 */
        public Step failed(Throwable error) { if (record != null) failure = error; return this; }

        /** 结束步骤并提交事件；幂等，多次 close 只提交一次 */
        @Override public void close() {
            if (record == null || closed) return; closed = true;
            try { collector.finish(record, started, failure == null, failure); }
            catch (Throwable ignored) { collector.captureFailed("manual"); }
        }
    }
}