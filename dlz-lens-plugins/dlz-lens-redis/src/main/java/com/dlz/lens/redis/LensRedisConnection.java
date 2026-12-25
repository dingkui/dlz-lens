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

/**
 * Spring Data Redis 连接代理：在保留返回值、异常与连接生命周期的前提下装饰 Redis 命令调用。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>JDK 动态代理同时实现目标对象的所有公有接口（如 RedisConnection、RedisClusterConnection、RedisCommands 等），
 *       避免业务代码把代理强制转换为具体子接口时失败；</li>
 *   <li>对 {@code *Commands()} 与 {@code getSentinelConnection()} 返回的命令/连接对象继续递归包装，
 *       否则业务通过 {@code connection.stringCommands()} 拿到的对象会绕过采集；</li>
 *   <li>过滤掉查询型/生命周期方法（isXxx、getNativeConnection、close、openPipeline、getConnection），不产生事件；</li>
 *   <li>采集前记录 pipeline/queueing 状态并打 REDIS_QUEUED 标签，提示这些命令实际尚未发送；</li>
 *   <li>用 {@link RedisCommandEvidence#IN_COMMAND} 防重入，finally 中无条件结束采集，保持原始异常语义；</li>
 *   <li>包装/采集异常只上报 {@code captureFailed("redis.spring-data")}，返回原始对象。</li>
 * </ul>
 */
public final class LensRedisConnection implements InvocationHandler {
    /** 被包装的原始连接对象 */
    private final Object delegate;
    /** 采集服务 */
    private final CaptureService collector;

    /** 私有构造：通过 {@link #wrap} 或内部递归包装创建 */
    private LensRedisConnection(Object delegate, CaptureService collector) { this.delegate = delegate; this.collector = collector; }

    /**
     * 包装 Spring Data {@link RedisConnection}，返回代理连接。
     */
    public static RedisConnection wrap(RedisConnection connection, CaptureService collector) {
        return (RedisConnection) wrapCommands(connection, RedisConnection.class, collector);
    }

    /**
     * 包装一个命令/连接对象：幂等（已包装直接返回），接口集合包含指定契约与目标类所有公有接口。
     */
    private static Object wrapCommands(Object target, Class<?> contract, CaptureService collector) {
        if (target == null) return null;
        if (Proxy.isProxyClass(target.getClass()) && Proxy.getInvocationHandler(target) instanceof LensRedisConnection) return target;
        Set<Class<?>> contracts = new LinkedHashSet<>();
        contracts.add(contract);
        interfaces(target.getClass(), contracts);
        return Proxy.newProxyInstance(contract.getClassLoader(), contracts.toArray(new Class<?>[0]),
                new LensRedisConnection(target, collector));
    }

    /** 递归收集类型及其父类的所有 public 接口 */
    private static void interfaces(Class<?> type, Set<Class<?>> output) {
        if (type == null) return;
        for (Class<?> contract : type.getInterfaces()) if (java.lang.reflect.Modifier.isPublic(contract.getModifiers())) output.add(contract);
        interfaces(type.getSuperclass(), output);
    }

    /**
     * 代理调用分发：Object 方法特殊处理；Commands/sentinel 返回对象递归包装；
     * 查询与生命周期方法直通；其余视为 Redis 命令并采集。
     */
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

    /**
     * 读取真实连接的 pipeline/queueing 状态；读取失败时返回 false（按普通命令处理）。
     */
    private boolean flag(String name) {
        if (!(delegate instanceof RedisConnection)) return false;
        try {
            RedisConnection connection = (RedisConnection) delegate;
            return "isPipelined".equals(name) ? connection.isPipelined() : connection.isQueueing();
        } catch (Throwable ignored) { return false; }
    }

    /**
     * 反射调用真实对象，并把 InvocationTargetException 还原为业务原始异常。
     */
    private Object call(Method method, Object[] args) throws Throwable {
        try { return method.invoke(delegate, args); }
        catch (InvocationTargetException error) { throw error.getTargetException(); }
    }
}