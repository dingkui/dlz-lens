package com.dlz.lens.jdbc.proxy;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.ContextSnapshot;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.*;

/**
 * Connection 代理 - 拦截 prepareStatement/createStatement/事务操作
 */
public class TracingConnection implements InvocationHandler {

    private final Connection delegate;
    private final CaptureService collector;

    private TracingConnection(Connection delegate, CaptureService collector) {
        this.delegate = delegate;
        this.collector = collector;
    }

    public static Connection wrap(Connection connection, CaptureService collector) {
        if (connection == null) return null;
        if (Proxy.isProxyClass(connection.getClass())
                && Proxy.getInvocationHandler(connection) instanceof TracingConnection) {
            return connection;
        }
        return (Connection) Proxy.newProxyInstance(
                TracingConnection.class.getClassLoader(),
                new Class[]{Connection.class},
                new TracingConnection(connection, collector)
        );
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        try {
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(name)) return proxy == args[0];
                if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                if ("toString".equals(name)) return "DLZ Lens Connection proxy for " + delegate;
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
            if ("prepareStatement".equals(name) && args != null && args.length > 0 && args[0] instanceof String) {
                long start = System.nanoTime();
                PreparedStatement ps;
                try { ps = (PreparedStatement) method.invoke(delegate, args); }
                catch (java.lang.reflect.InvocationTargetException failure) {
                    record(ExecuteType.OTHER_SQL, (String) args[0], start, false, failure.getTargetException());
                    throw failure.getTargetException();
                }
                try { return new TracingStatement(ps, (String) args[0], collector); }
                catch (Throwable failure) { collector.captureFailed("jdbc"); return ps; }
            }
            if ("createStatement".equals(name)) {
                Statement stmt = (Statement) method.invoke(delegate, args);
                try { return wrapStatement(stmt); }
                catch (Throwable failure) { collector.captureFailed("jdbc"); return stmt; }
            }

            // 事务操作追踪
            if ("setAutoCommit".equals(name) && args != null && args.length == 1) {
                boolean autoCommit = Boolean.TRUE.equals(args[0]);
                long start = System.nanoTime();
                try {
                    Object result = method.invoke(delegate, args);
                    if (autoCommit) markTxEnd("COMMIT", start, true, null);
                    else markTxStart();
                    return result;
                } catch (java.lang.reflect.InvocationTargetException e) {
                    Throwable cause = e.getTargetException();
                    if (autoCommit) markTxEnd("COMMIT", start, false, cause);
                    throw cause;
                }
            }
            if ("commit".equals(name)) {
                return invokeTxEnd(method, args, "COMMIT");
            }
            if ("rollback".equals(name) && (args == null || args.length == 0)) {
                return invokeTxEnd(method, args, "ROLLBACK");
            }
            if ("rollback".equals(name) && args != null && args.length == 1) {
                return invokeTxAction(method, args, "ROLLBACK_SAVEPOINT");
            }

            // 其他方法直接委托
            return method.invoke(delegate, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private void record(ExecuteType type, String sql, long start, boolean success, Throwable error) {
        try { collector.finish(collector.newRecord(type, sql, 3), start, success, error); }
        catch (Throwable ignored) { collector.captureFailed("jdbc"); }
    }

    private Statement wrapStatement(Statement stmt) {
        // 普通 Statement 也用反射包一层
        return (Statement) Proxy.newProxyInstance(
                TracingConnection.class.getClassLoader(),
                new Class[]{Statement.class},
                new TracingStatementHandler(stmt, collector)
        );
    }

    private void markTxStart() {
        try {
        TraceContext ctx = CaptureContexts.current();
        if (ctx != null && ctx.getTransactionId() == null) {
            String txId = "tx-" + System.nanoTime();
            ctx.startTransaction(txId);
            long start = System.nanoTime();
            CaptureRecord record = collector.newRecord(ExecuteType.TX, "BEGIN", 2);
            record.setTransactionId(txId);
            collector.finish(record, start, true, null);
        }

        } catch (Throwable ignored) { collector.captureFailed("jdbc"); }
    }

    private Object invokeTxEnd(Method method, Object[] args, String action) throws Throwable {
        long start = System.nanoTime();
        try {
            Object result = method.invoke(delegate, args);
            markTxEnd(action, start, true, null);
            return result;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            markTxEnd(action, start, false, cause);
            throw cause;
        }
    }

    private Object invokeTxAction(Method method, Object[] args, String action) throws Throwable {
        long start = System.nanoTime();
        try {
            Object result = method.invoke(delegate, args);
            markTxAction(action, start, true, null);
            return result;
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            markTxAction(action, start, false, cause);
            throw cause;
        }
    }

    private void markTxEnd(String action, long start, boolean success, Throwable error) {
        try {
        TraceContext ctx = CaptureContexts.current();
        if (ctx != null && ctx.getTransactionId() != null) {
            CaptureRecord record = collector.newRecord(ExecuteType.TX, action, 2);
            record.setTransactionId(ctx.getTransactionId());
            collector.finish(record, start, success, error);
            if (success) ctx.endTransaction();
        }

        } catch (Throwable ignored) { collector.captureFailed("jdbc"); }
        finally { if (success && CaptureContexts.current() != null) CaptureContexts.current().endTransaction(); }
    }

    private void markTxAction(String action, long start, boolean success, Throwable error) {
        try {
        TraceContext ctx = CaptureContexts.current();
        if (ctx != null && ctx.getTransactionId() != null) {
            CaptureRecord record = collector.newRecord(ExecuteType.TX, action, 2);
            record.setTransactionId(ctx.getTransactionId());
            collector.finish(record, start, success, error);
        }

        } catch (Throwable ignored) { collector.captureFailed("jdbc"); }
    }

    /**
     * 普通 Statement 代理（只拦截 execute/executeQuery/executeUpdate 带 SQL 参数的方法）
     */
    private static class TracingStatementHandler implements InvocationHandler {
        private final Statement delegate;
        private final CaptureService collector;

        TracingStatementHandler(Statement delegate, CaptureService collector) {
            this.delegate = delegate;
            this.collector = collector;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            try {
                if (("executeQuery".equals(name) || "executeUpdate".equals(name) || "execute".equals(name)
                        || "executeLargeUpdate".equals(name))
                        && args != null && args.length >= 1 && args[0] instanceof String) {
                    String sql = (String) args[0];
                    long start = System.nanoTime();
                    Object result;
                    try { result = method.invoke(delegate, args); }
                    catch (java.lang.reflect.InvocationTargetException failure) {
                        safeRecord(sql, start, false, failure.getTargetException());
                        throw failure.getTargetException();
                    }
                    safeRecord(sql, start, true, null);
                    return result;
                }
                return method.invoke(delegate, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getTargetException();
            }
        }

        private void safeRecord(String sql, long start, boolean success, Throwable error) {
            try { collector.finish(collector.newRecord(detectType(sql), sql, 4), start, success, error); }
            catch (Throwable ignored) { collector.captureFailed("jdbc"); }
        }

        private ExecuteType detectType(String sql) {
            if (sql == null) return ExecuteType.OTHER_SQL;
            String s = sql.trim().toUpperCase();
            if (s.startsWith("SELECT") || s.startsWith("WITH")) return ExecuteType.SELECT;
            if (s.startsWith("INSERT")) return ExecuteType.INSERT;
            if (s.startsWith("UPDATE")) return ExecuteType.UPDATE;
            if (s.startsWith("DELETE")) return ExecuteType.DELETE;
            return ExecuteType.OTHER_SQL;
        }
    }
}
