package com.dlz.lens.jdbc.proxy;

import com.dlz.lens.protocol.plugin.CaptureService;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;

/**
 * DataSource 代理：包装 {@code getConnection()} 返回的 {@link TracingConnection}，是所有 JDBC SQL 采集的入口。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>使用 JDK 动态代理而不是继承/字节码增强，不依赖具体连接池实现（Hikari、Druid、Tomcat JDBC 等均可）；</li>
 *   <li>只拦截 {@code getConnection}，其余方法原样委托给真实 DataSource；</li>
 *   <li>包装本身失败时捕获异常并上报 {@code captureFailed("jdbc")}，返回未包装的原始 Connection，保证业务不受影响；</li>
 *   <li>{@link #wrap} 幂等：已包装的 DataSource 不会重复包装；</li>
 *   <li>正确处理 {@code Object.equals/hashCode/toString} 与 JDBC 的 {@code unwrap/isWrapperFor} 语义，
 *       避免连接池或框架将其误认为普通代理而无法解包。</li>
 * </ul>
 */
public class ProxyDataSource implements InvocationHandler {

    /** 被包装的真实 DataSource */
    private final DataSource delegate;
    /** 采集服务 */
    private final CaptureService collector;

    /**
     * 私有构造：强制通过 {@link #wrap(DataSource, CaptureService)} 创建代理。
     */
    private ProxyDataSource(DataSource delegate, CaptureService collector) {
        this.delegate = delegate;
        this.collector = collector;
    }

    /**
     * 包装一个 DataSource；入参为 null 时返回 null，已包装则直接返回原对象。
     *
     * @param dataSource 原始数据源
     * @param collector  采集服务
     * @return 代理后的数据源
     */
    public static DataSource wrap(DataSource dataSource, CaptureService collector) {
        if (dataSource == null) return null;
        if (isWrapped(dataSource)) return dataSource;
        return (DataSource) Proxy.newProxyInstance(
                ProxyDataSource.class.getClassLoader(),
                new Class[]{DataSource.class},
                new ProxyDataSource(dataSource, collector)
        );
    }

    /**
     * 判断指定 DataSource 是否已经被本代理包装。
     */
    public static boolean isWrapped(DataSource dataSource) {
        return dataSource != null
                && Proxy.isProxyClass(dataSource.getClass())
                && Proxy.getInvocationHandler(dataSource) instanceof ProxyDataSource;
    }

    /**
     * 代理调用分发：拦截 getConnection 返回 {@link TracingConnection}，其余委托给真实 DataSource。
     * 通过反射调用产生的 {@link java.lang.reflect.InvocationTargetException} 会还原为业务真实异常抛出。
     */
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        try {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(name)) return proxy == args[0];
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("toString".equals(name)) return "DLZ Lens DataSource proxy for " + delegate;
            }
            if ("unwrap".equals(name) && args != null && args.length == 1 && args[0] instanceof Class) {
                Class<?> type = (Class<?>) args[0];
                if (type.isInstance(proxy)) return proxy;
                if (type.isInstance(delegate)) return delegate;
            }
            if ("isWrapperFor".equals(name) && args != null && args.length == 1 && args[0] instanceof Class) {
                Class<?> type = (Class<?>) args[0];
                return type.isInstance(proxy) || type.isInstance(delegate) || delegate.isWrapperFor(type);
            }
            // 拦截 getConnection
            if ("getConnection".equals(name)) {
                Connection conn = (Connection) method.invoke(delegate, args);
                try { return TracingConnection.wrap(conn, collector); }
                catch (Throwable failure) { collector.captureFailed("jdbc"); return conn; }
            }
            // 其他方法直接委托
            return method.invoke(delegate, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getTargetException();
        }
    }
}