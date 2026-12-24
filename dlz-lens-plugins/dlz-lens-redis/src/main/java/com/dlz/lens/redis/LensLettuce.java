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

/** Explicit adapter for native Lettuce connection users. Reactive commands stay unchanged. */
public final class LensLettuce {
    private LensLettuce() {}

    @SuppressWarnings("unchecked")
    public static <K, V> StatefulRedisConnection<K, V> wrap(StatefulRedisConnection<K, V> connection, CaptureService collector) {
        if (connection == null || collector == null) return connection;
        if (Proxy.isProxyClass(connection.getClass()) && Proxy.getInvocationHandler(connection) instanceof ConnectionHandler) return connection;
        return (StatefulRedisConnection<K, V>) Proxy.newProxyInstance(StatefulRedisConnection.class.getClassLoader(),
                new Class<?>[]{StatefulRedisConnection.class}, new ConnectionHandler(connection, collector));
    }

    private static class ConnectionHandler implements java.lang.reflect.InvocationHandler {
        final Object connection;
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

    private static void complete(ContextSnapshot snapshot, CaptureService collector) {
        try { if (snapshot != null) snapshot.complete(); }
        catch (Throwable ignored) { collector.captureFailed("redis.lettuce"); }
    }

    private static Throwable unwrap(Throwable error) {
        return error instanceof java.util.concurrent.CompletionException && error.getCause() != null ? error.getCause() : error;
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target, args); }
        catch (InvocationTargetException error) { throw error.getTargetException(); }
    }
}
