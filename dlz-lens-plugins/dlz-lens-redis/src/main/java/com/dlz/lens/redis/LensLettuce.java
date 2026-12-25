package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;
import io.lettuce.core.api.StatefulRedisConnection;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletionStage;

/**
 * 原生 Lettuce 连接显式适配器：包装 {@link StatefulRedisConnection}，采集其同步/异步命令调用。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>面向直接使用 lettuce-core 的用户，通过 {@link #wrap} 显式包装；Reactive 命令保持原样不采集；</li>
 *   <li>只拦截 {@code sync()} 与 {@code async()} 方法，对返回的命令接口再次创建动态代理，
 *       在命令方法调用时采集；其他方法原样委托；</li>
 *   <li>异步命令返回 {@link CompletionStage} 时，在 {@code whenComplete} 回调中结束采集并用
 *       {@link AtomicBoolean} 确保只完成一次；同时在调用前捕获 {@link ContextSnapshot}，
 *       使异步完成回调/下游能延续正确的链路上下文，并保证完成时释放快照（{@code complete()}）；</li>
 *   <li>同步抛出异常、异步 future 异常都按失败记录；{@code CompletionException} 会解包为真实 cause；</li>
 *   <li>参数与结果绝不写入记录，仅由 {@link RedisCommandEvidence} 记录命令名与 key 指纹；</li>
 *   <li>命令调用期间使用 {@code IN_COMMAND} 防止重入；适配器任何异常只上报 {@code captureFailed("redis.lettuce")}。</li>
 * </ul>
 */
public final class LensLettuce {
    /** 工具类，禁止实例化 */
    private LensLettuce() {}

    /**
     * 包装一个 Lettuce 连接；入参为空返回原值，已包装则幂等返回。
     *
     * @param connection 原始连接
     * @param collector  采集服务
     * @return 代理连接
     */
    @SuppressWarnings("unchecked")
    public static <K, V> StatefulRedisConnection<K, V> wrap(StatefulRedisConnection<K, V> connection, CaptureService collector) {
        if (connection == null || collector == null) return connection;
        if (Proxy.isProxyClass(connection.getClass()) && Proxy.getInvocationHandler(connection) instanceof ConnectionHandler) return connection;
        return (StatefulRedisConnection<K, V>) Proxy.newProxyInstance(StatefulRedisConnection.class.getClassLoader(),
                new Class<?>[]{StatefulRedisConnection.class}, new ConnectionHandler(connection, collector));
    }

    /** 连接代理处理器：拦截 sync()/async() 并包装返回的命令接口 */
    private static class ConnectionHandler implements java.lang.reflect.InvocationHandler {
        /** 原始连接 */
        final Object connection;
        /** 采集服务 */
        final CaptureService collector;
        ConnectionHandler(Object connection, CaptureService collector) { this.connection = connection; this.collector = collector; }
        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = call(connection, method, args);
            if ("sync".equals(method.getName()) || "async".equals(method.getName())) {
                try {
                    return Proxy.newProxyInstance(method.getReturnType().getClassLoader(), new Class<?>[]{method.getReturnType()},
                            (commandProxy, command, commandArgs) -> execute(result, command, commandArgs, collector));
                } catch (RuntimeException | LinkageError ignored) { collector.captureFailed("redis.lettuce"); return result; }
            }
            return result;
        }
    }

    /**
     * 命令代理执行逻辑：过滤非业务方法后创建采集记录，记录调用耗时；
     * 若返回 CompletionStage 则在完成回调中结束采集并释放上下文快照，否则同步结束。
     */
    private static Object execute(Object delegate, Method method, Object[] args, CaptureService collector) throws Throwable {
        if (method.getDeclaringClass() == Object.class || "getStatefulConnection".equals(method.getName())
                || "setTimeout".equals(method.getName()) || "getTimeout".equals(method.getName())
                || "close".equals(method.getName()) || "isOpen".equals(method.getName())
                || "dispatch".equals(method.getName())) return call(delegate, method, args);
        CaptureRecord record = RedisCommandEvidence.begin(collector, method.getName(), args);
        ContextSnapshot captured = null;
        try {
            if (record != null && collector.isRecordCaptureEnabled(record)
                    && CompletionStage.class.isAssignableFrom(method.getReturnType())) captured = CaptureContexts.capture();
        } catch (Throwable ignored) { collector.captureFailed("redis.lettuce"); }
        final ContextSnapshot snapshot = captured;
        long started = System.nanoTime();
        Boolean previous = RedisCommandEvidence.IN_COMMAND.get();
        RedisCommandEvidence.IN_COMMAND.set(true);
        Object result;
        try {
            result = call(delegate, method, args);
        } catch (Throwable error) {
            RedisCommandEvidence.finish(collector, record, started, error);
            complete(snapshot, collector);
            throw error;
        } finally {
            if (previous == null) RedisCommandEvidence.IN_COMMAND.remove(); else RedisCommandEvidence.IN_COMMAND.set(previous);
        }
        if (result instanceof CompletionStage && record != null) {
            java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
            try {
                ((CompletionStage<?>) result).whenComplete((value, error) -> {
                    if (finished.compareAndSet(false, true)) {
                        RedisCommandEvidence.finishResult(collector, record, started, unwrap(error), value);
                        complete(snapshot, collector);
                    }
                });
            } catch (Throwable ignored) {
                collector.captureFailed("redis.lettuce");
                if (finished.compareAndSet(false, true)) complete(snapshot, collector);
            }
        } else {
            RedisCommandEvidence.finishResult(collector, record, started, null, result);
            complete(snapshot, collector);
        }
        return result;
    }

    /** 安全释放上下文快照；失败只上报降级 */
    private static void complete(ContextSnapshot snapshot, CaptureService collector) {
        try { if (snapshot != null) snapshot.complete(); }
        catch (Throwable ignored) { collector.captureFailed("redis.lettuce"); }
    }

    /** 解包 CompletionException 获取真实 cause */
    private static Throwable unwrap(Throwable error) {
        return error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    /** 反射调用并还原原始异常 */
    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException error) { throw error.getTargetException(); }
    }
}