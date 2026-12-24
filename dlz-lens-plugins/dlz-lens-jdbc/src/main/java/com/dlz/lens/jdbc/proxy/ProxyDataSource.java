package com.dlz.lens.jdbc.proxy;

import com.dlz.lens.protocol.plugin.CaptureService;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;

/**
 * DataSource 代理 - 包装 getConnection 返回 TracingConnection
 * 使用 JDK 动态代理，不依赖具体连接池实现
 */
public class ProxyDataSource implements InvocationHandler {

    private final DataSource delegate;
    private final CaptureService collector;

    private ProxyDataSource(DataSource delegate, CaptureService collector) {
        this.delegate = delegate;
        this.collector = collector;
    }

    /**
     * 包装一个 DataSource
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

    public static boolean isWrapped(DataSource dataSource) {
        return dataSource != null
                && Proxy.isProxyClass(dataSource.getClass())
                && Proxy.getInvocationHandler(dataSource) instanceof ProxyDataSource;
    }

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
