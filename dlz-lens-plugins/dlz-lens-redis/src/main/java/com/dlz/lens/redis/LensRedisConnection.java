package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import org.springframework.data.redis.connection.RedisConnection;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;

/** Decorates Spring Data commands while preserving results, exceptions and connection lifecycle. */
public final class LensRedisConnection implements InvocationHandler {
    private final Object delegate;
    private final CaptureService collector;

    private LensRedisConnection(Object delegate, CaptureService collector) { this.delegate = delegate; this.collector = collector; }

    public static RedisConnection wrap(RedisConnection connection, CaptureService collector) {
        return (RedisConnection) wrapCommands(connection, RedisConnection.class, collector);
    }

    private static Object wrapCommands(Object target, Class<?> contract, CaptureService collector) {
        if (target == null) return null;
        if (Proxy.isProxyClass(target.getClass()) && Proxy.getInvocationHandler(target) instanceof LensRedisConnection) return target;
        Set<Class<?>> contracts = new LinkedHashSet<>();
        contracts.add(contract);
        interfaces(target.getClass(), contracts);
        return Proxy.newProxyInstance(contract.getClassLoader(), contracts.toArray(new Class<?>[0]),
                new LensRedisConnection(target, collector));
    }

    private static void interfaces(Class<?> type, Set<Class<?>> output) {
        if (type == null) return;
        for (Class<?> contract : type.getInterfaces()) if (java.lang.reflect.Modifier.isPublic(contract.getModifiers())) output.add(contract);
        interfaces(type.getSuperclass(), output);
    }

    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if (method.getDeclaringClass() == Object.class) {
            if ("equals".equals(name)) return proxy == args[0];
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            return "LensRedisConnection(" + delegate.getClass().getSimpleName() + ")";
        }
        if (name.endsWith("Commands") || "getSentinelConnection".equals(name)) {
            Object result = call(method, args);
            try { return method.getReturnType().isInterface() ? wrapCommands(result, method.getReturnType(), collector) : result; }
            catch (Throwable ignored) { collector.captureFailed("redis.spring-data"); return result; }
        }
        if (name.startsWith("is") || name.startsWith("getNative") || "close".equals(name)
                || "openPipeline".equals(name) || "getConnection".equals(name)) return call(method, args);
        CaptureRecord record = RedisCommandEvidence.begin(collector, name, args);
        long started = System.nanoTime();
        try { if (record != null) {
            boolean pipelined = flag("isPipelined"), queueing = flag("isQueueing");
            if (pipelined || queueing) record.addTag("REDIS_QUEUED");
        } } catch (Throwable ignored) { collector.captureFailed("redis.spring-data"); }
        Throwable failure = null;
        Boolean previous = RedisCommandEvidence.IN_COMMAND.get();
        RedisCommandEvidence.IN_COMMAND.set(true);
        Object result = null;
        try { return result = call(method, args); }
        catch (Throwable t) { failure = t; throw t; }
        finally {
            if (previous == null) RedisCommandEvidence.IN_COMMAND.remove(); else RedisCommandEvidence.IN_COMMAND.set(previous);
            RedisCommandEvidence.finishResult(collector, record, started, failure, result);
        }
    }

    private boolean flag(String name) {
        if (!(delegate instanceof RedisConnection)) return false;
        try {
            RedisConnection connection = (RedisConnection) delegate;
            return "isPipelined".equals(name) ? connection.isPipelined() : connection.isQueueing();
        } catch (Throwable ignored) { return false; }
    }

    private Object call(Method method, Object[] args) throws Throwable {
        try { return method.invoke(delegate, args); }
        catch (InvocationTargetException error) { throw error.getTargetException(); }
    }
}
