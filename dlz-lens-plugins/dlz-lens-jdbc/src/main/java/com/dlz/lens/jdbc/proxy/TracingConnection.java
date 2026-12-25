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
 * Connection 代理：拦截 Statement 创建与事务边界操作，是 JDBC 插件的事务/语句采集核心。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>{@code prepareStatement(String, ...)} 返回 {@link TracingStatement}，在参数设置与执行阶段采集 SQL 与参数；</li>
 *   <li>{@code createStatement()} 返回内部 {@code TracingStatementHandler} 动态代理，只拦截带 SQL 参数的 execute* 方法；</li>
 *   <li>通过 {@code setAutoCommit(false)} 开启事务，{@code commit}/{@code rollback}/{@code setAutoCommit(true)} 结束事务，
 *       生成 {@code ExecuteType.TX} 事件（BEGIN / COMMIT / ROLLBACK / ROLLBACK_SAVEPOINT）；</li>
 *   <li>事务 ID 保存在 {@link TraceContext} 中，后续 SQL 事件可据此关联到同一事务；</li>
 *   <li>包装/记录失败均只上报 {@code captureFailed("jdbc")}，返回原始对象或原始异常；</li>
 *   <li>保持 Object 方法与 JDBC unwrap/isWrapperFor 语义，兼容连接池。</li>
 * </ul>
 */
public class TracingConnection implements InvocationHandler {

    /** 被包装的真实连接 */
    private final Connection delegate;
    /** 采集服务 */
    private final CaptureService collector;

    /** 私有构造：通过 {@link #wrap(Connection, CaptureService)} 创建 */
    private TracingConnection(Connection delegate, CaptureService collector) {
        this.delegate = delegate;
        this.collector = collector;
    }

    /**
     * 包装一个 Connection；入参为 null 返回 null，已包装则直接返回原对象。
     *
     * @param connection 原始连接
     * @param collector  采集服务
     * @return 代理连接
     */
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

    /**
     * 代理调用分发：分别处理 Object 方法、unwrap/isWrapperFor、语句创建、事务方法，其余委托。
     */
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

    /**
     * 记录一次 prepareStatement 失败（创建语句本身失败时只有 SQL 文本可用）。
     */
    private void record(ExecuteType type, String sql, long start, boolean success, Throwable error) {
        try { collector.finish(collector.newRecord(type, sql, 3), start, success, error); }
        catch (Throwable ignored) { collector.captureFailed("jdbc"); }
    }

    /**
     * 为普通 Statement 创建动态代理，只拦截带 SQL 参数的执行方法。
     */
    private Statement wrapStatement(Statement stmt) {
        // 普通 Statement 也用反射包一层
        return (Statement) Proxy.newProxyInstance(
                TracingConnection.class.getClassLoader(),
                new Class[]{Statement.class},
                new TracingStatementHandler(stmt, collector)
        );
    }

    /**
     * 标记事务开始：仅在当前追踪上下文存在且尚未处于事务中时生成 txId，
     * 调用 {@link TraceContext#startTransaction(String)} 并记录一条 BEGIN 事件。
     */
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

    /**
     * 执行 commit / rollback 并记录对应事务结束事件；保留原始异常语义。
     */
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

    /**
     * 执行带保存点参数的 rollback 并记录 ROLLBACK_SAVEPOINT 事件。
     */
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

    /**
     * 记录事务结束事件。成功时结束上下文事务（{@link TraceContext#endTransaction()}）并确保在 finally 中清理。
     */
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

    /**
     * 记录保存点回滚事件（不结束整个事务）。
     */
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
     * 普通 Statement 代理：只拦截 execute/executeQuery/executeUpdate/executeLargeUpdate 且首个参数为 SQL 字符串的调用，
     * 其他方法与参数原样委托。
     */
    private static class TracingStatementHandler implements InvocationHandler {
        /** 被包装的普通 Statement */
        private final Statement delegate;
        /** 采集服务 */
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

        /** 采集失败不影响执行；入队深度 4 用于过滤代理层栈帧 */
        private void safeRecord(String sql, long start, boolean success, Throwable error) {
            try { collector.finish(collector.newRecord(detectType(sql), sql, 4), start, success, error); }
            catch (Throwable ignored) { collector.captureFailed("jdbc"); }
        }

        /** 按 SQL 前缀粗略识别语句类型，仅用于展示分类 */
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