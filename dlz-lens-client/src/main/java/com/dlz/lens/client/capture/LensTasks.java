package com.dlz.lens.client.capture;

import com.dlz.lens.client.context.LensLogContext;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.model.TriggerType;
import org.slf4j.MDC;

import java.util.regex.Pattern;

/**
 * 任务包装器：为定时任务、消息消费等非 HTTP 入口建立独立故事上下文。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li>只包装“一次同步处理器调用”，不包装消费循环或阻塞轮询，避免把等待时间计入故事；</li>
 *   <li>每次调用创建新的 {@link RuntimeTraceContext}（新 storyInstanceId），traceId 优先使用调用方传入的
 *       不透明 correlationId（校验格式），否则沿用当前线程 traceId；重试会获得独立故事实例；</li>
 *   <li>自动填充触发类型、路由模板 {@code /task/<name>}、入口类名与方法名（name 格式 {@code 类名.方法名}）；</li>
 *   <li>绑定期间同步设置 MDC traceId 使日志可关联；结束时无论成功失败都调用
 *       {@code runtime.completeTrace} 提交完成事实，并恢复父上下文与 MDC；</li>
 *   <li>遥测异常绝不遮蔽业务返回值或触发重试。</li>
 * </ul>
 *
 * <p>用法：{@code lensTasks.run(TriggerType.SCHEDULED, "com.foo.Job.run", null, () -> {...})}。</p>
 */
public final class LensTasks {
    /** 任务名格式：字母数字下划线美元点短横线，1~240 字符 */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_$.-]{1,240}");
    /** 关联 ID 格式：字母数字下划线短横线，8~64 字符 */
    private static final Pattern TRACE = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    /** 采集运行时 */
    private final ClientCaptureRuntime runtime;

    /**
     * 构造任务包装器。
     *
     * @param runtime 采集运行时
     */
    public LensTasks(ClientCaptureRuntime runtime) {
        this.runtime = runtime;
    }

    /** 可抛受检异常的任务动作 */
    @FunctionalInterface
    public interface Action<T, E extends Throwable> {
        T invoke() throws E;
    }

    /**
     * 以无返回值 Runnable 形式执行任务（内部委托 {@link #call}）。
     *
     * @param type          触发类型
     * @param name          任务名（类名.方法名）
     * @param correlationId 不透明的关联 ID，可为 null
     * @param action        任务逻辑
     */
    public void run(TriggerType type, String name, String correlationId, Runnable action) {
        call(type, name, correlationId, () -> { action.run(); return null; });
    }

    /**
     * 在独立故事上下文中执行任务并自动提交完成事实。
     *
     * <p>只传不透明关联 ID；重试获得独立 storyInstanceId。运行时未启动、处于抑制、类型为空/HTTP
     * 或名称非法时直接执行原动作，不采集。Type 为 HTTP 的入口由 Server/Servlet 桥接负责。</p>
     *
     * @param type          触发类型
     * @param name          任务名（类名.方法名）
     * @param correlationId 关联 ID，格式合法时作为 traceId
     * @param action        任务逻辑
     * @param <T>           返回值类型
     * @param <E>           受检异常类型
     * @return 任务返回值
     * @throws E 任务原始异常，原样传播
     */
    public <T, E extends Throwable> T call(TriggerType type, String name, String correlationId,
                                          Action<T, E> action) throws E {
        if (runtime == null || !runtime.isStarted() || CaptureSuppression.isSuppressed()
                || type == null || type == TriggerType.HTTP || name == null || !NAME.matcher(name).matches())
            return action.invoke();

        RuntimeTraceContext parent = RuntimeTraceContext.get();
        String traceId = correlationId != null && TRACE.matcher(correlationId).matches()
                ? correlationId : RuntimeTraceContext.currentTraceId();
        RuntimeTraceContext context = new RuntimeTraceContext(traceId);
        context.setTriggerType(type);
        context.setRouteTemplate("/task/" + name);
        int split = name.lastIndexOf('.');
        if (split > 0) context.setEntryClassName(name.substring(0, split));
        context.setEntryMethodName(name.substring(split + 1));
        String previous = MDC.get(LensLogContext.TRACE_ID);
        RuntimeTraceContext.bind(context);
        Throwable failure = null;
        try {
            LensLogContext.put(context.getTraceId());
            return action.invoke();
        } catch (Throwable error) {
            failure = error;
            throw error;
        } finally {
            try {
                runtime.completeTrace(context, 0, failure);
            } catch (RuntimeException ignored) {
                // Telemetry must never mask the handler result or trigger a retry.
            } finally {
                if (parent == null) RuntimeTraceContext.unbind();
                else RuntimeTraceContext.bind(parent);
                LensLogContext.put(previous);
            }
        }
    }
}