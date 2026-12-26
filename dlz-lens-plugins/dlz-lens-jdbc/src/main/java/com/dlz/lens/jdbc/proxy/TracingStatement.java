package com.dlz.lens.jdbc.proxy;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.plugin.SemanticContext;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.model.MapperLocation;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.MaskedValue;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.*;
import java.util.Calendar;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * PreparedStatement 代理：拦截 execute / executeQuery / executeUpdate 等执行方法，
 * 采集 SQL 文本、绑定参数、耗时、影响行数、成功失败以及 Mapper 位置来源。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>直接实现 {@link PreparedStatement}（委托模式），而不是动态代理：PreparedStatement 方法数量多但行为简单，
 *       显式转发便于精确覆盖不同 JDBC 驱动可能调用的重载方法；</li>
 *   <li>参数在 {@code setXxx} 时记录到 {@code params}（按参数下标 TreeMap），执行时通过 {@code snapshotParams()}
 *       生成按位排列的 {@code Object[]} 放入 {@link CaptureRecord#setParamArray}；</li>
 *   <li>开启参数采集时记录 SQL 绑定值。关闭时只保存 {@link MaskedValue} 类型占位。
 *       显式传入的掩码和流、Blob、Clob 等大对象始终保留类型占位。</li>
 *   <li>Mapper 来源：构造时优先读取 {@link SemanticContext#getMapperLocation()} 并快照保存，
 *       记录时优先取当前语义上下文中的位置，确保 MyBatis 拦截器设置的 Mapper 信息能关联到本次 SQL；</li>
 *   <li>批处理：addBatch 时保存当前参数快照到 {@code batchParams}，executeBatch 结束后清空；</li>
 *   <li>所有采集异常被捕获并上报 {@code captureFailed("jdbc")}，SQL 执行结果与异常原样返回/抛出。</li>
 * </ul>
 */
public class TracingStatement implements PreparedStatement {

    /** 被包装的真实 PreparedStatement */
    private final PreparedStatement delegate;
    /** 预编译的 SQL 文本 */
    private final String sql;
    /** 采集服务 */
    private final CaptureService collector;
    /** 构造时从语义上下文快照的 Mapper 位置（可能为 null） */
    private final MapperLocation mapperLocation;
    /** 当前已设置的参数（参数下标 -> 值或 MaskedValue） */
    private final Map<Integer, Object> params = new TreeMap<>();
    /** 批处理期间各批次的参数快照 */
    private final List<Object[]> batchParams = new ArrayList<>();

    /**
     * 构造代理（由 {@link TracingConnection} 内部调用）。
     *
     * @param delegate  真实 PreparedStatement
     * @param sql       预编译 SQL
     * @param collector 采集服务
     */
    TracingStatement(PreparedStatement delegate, String sql, CaptureService collector) {
        this.delegate = delegate;
        this.sql = sql;
        this.collector = collector;
        Object location = SemanticContext.getMapperLocation();
        this.mapperLocation = location instanceof MapperLocation ? (MapperLocation) location : null;
    }

    /**
     * 按 SQL 前缀粗略识别执行类型（SELECT/WITH/SHOW/DESCRIBE 归为查询）。
     * 仅用于分类与展示，不做完整 SQL 解析。
     */
    private ExecuteType detectType(String sql) {
        if (sql == null) return ExecuteType.OTHER_SQL;
        String s = sql.trim().toUpperCase();
        if (s.startsWith("SELECT") || s.startsWith("WITH") || s.startsWith("SHOW") || s.startsWith("DESCRIBE")) return ExecuteType.SELECT;
        if (s.startsWith("INSERT")) return ExecuteType.INSERT;
        if (s.startsWith("UPDATE")) return ExecuteType.UPDATE;
        if (s.startsWith("DELETE")) return ExecuteType.DELETE;
        return ExecuteType.OTHER_SQL;
    }

    /**
     * 记录一次 SQL 执行：创建 CaptureRecord，附带参数快照、影响行数与 Mapper 位置，并提交 finish。
     * 任何采集异常只上报降级，不影响业务。
     *
     * @param executedSql  实际执行的 SQL（批量时为带批注的 SQL）
     * @param startNanos   开始时间（System.nanoTime）
     * @param success      是否成功
     * @param error        失败异常，成功为 null
     * @param affectedRows 影响行数，未知为 null
     */
    private void recordExecute(String executedSql, long startNanos, boolean success, Throwable error, Integer affectedRows) {
        try {
            CaptureRecord record = collector.newRecord(detectType(executedSql), executedSql, 3);
            if (executedSql != null && executedSql.endsWith(" /* batch */")) {
                // Keep a single timing/event but preserve the argument order of every addBatch().
                record.setParamArray(batchBindings(record));
            } else {
                record.setParamArray(snapshotParams());
            }
            if (affectedRows != null) {
                record.setAffectedRows(affectedRows);
            }
            // 从 SemanticContext 读取 MapperLocation（MyBatis 模块设置的）
            Object mapperLoc = SemanticContext.getMapperLocation();
            if (mapperLoc instanceof MapperLocation) record.setMapperLocation((MapperLocation) mapperLoc);
            else if (mapperLocation != null) record.setMapperLocation(mapperLocation);
            collector.finish(record, startNanos, success, error);
        } catch (Throwable ignored) { collector.captureFailed("jdbc"); }
    }

    // ==================== 拦截的核心方法 ====================
    // 以下重载覆盖 PreparedStatement 的无参执行方法与 Statement 的带 SQL 参数执行方法；
    // 每个方法都测量耗时、记录成功/失败，并将原始结果或异常原样返回/抛出。

    /** 执行无参查询，记录结果集不包含行数信息（affectedRows 保持未知） */
    @Override
    public ResultSet executeQuery() throws SQLException {
        long start = System.nanoTime();
        try {
            ResultSet rs = delegate.executeQuery();
            recordExecute(sql, start, true, null, null);
//            return new TracingResultSet(rs);
            return rs;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行无参更新，记录返回的影响行数 */
    @Override
    public int executeUpdate() throws SQLException {
        long start = System.nanoTime();
        try {
            int rows = delegate.executeUpdate();
            recordExecute(sql, start, true, null, rows);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行任意语句（execute），不记录影响行数 */
    @Override
    public boolean execute() throws SQLException {
        long start = System.nanoTime();
        try {
            boolean result = delegate.execute();
            recordExecute(sql, start, true, null, null);
            return result;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行大更新，将 long 行数安全收窄为 int（JDBC 协议字段限制） */
    @Override
    public long executeLargeUpdate() throws SQLException {
        long start = System.nanoTime();
        try {
            long rows = delegate.executeLargeUpdate();
            recordExecute(sql, start, true, null, (int) rows);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行批处理：在 SQL 后附加 batch 批注记录为一次事件，结束后清空批次参数快照 */
    @Override
    public int[] executeBatch() throws SQLException {
        long start = System.nanoTime();
        try {
            int[] rows = delegate.executeBatch();
            recordExecute(sql + " /* batch */", start, true, null, null);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql + " /* batch */", start, false, e, null);
            throw e;
        } finally {
            batchParams.clear();
        }
    }

    /** 加入批处理：在委托执行的同时保存当前参数快照 */
    @Override
    public void addBatch() throws SQLException {
        delegate.addBatch();
        // A 257th entry marks an oversized batch. Never emit just the last binding.
        if (batchParams.size() <= 256 && collector.captureParameters()) batchParams.add(snapshotParams());
    }

    private Object[] batchBindings(CaptureRecord record) {
        if (batchParams.isEmpty() || batchParams.size() > 256) return new Object[0];
        int width = batchParams.get(0).length;
        if (width == 0 || width > 1024 / batchParams.size()) return new Object[0];
        Object[] values = new Object[width * batchParams.size()];
        int start = 0;
        for (Object[] row : batchParams) {
            if (row.length != width) return new Object[0];
            System.arraycopy(row, 0, values, start, width);
            start += width;
        }
        record.addTag("JDBC_BATCH_SIZE=" + batchParams.size());
        return values;
    }

    /**
     * 记录一个绑定参数：在未开启参数采集时只保存 {@link MaskedValue}（仅类型），
     * 已开启或调用方已传入 MaskedValue 时保存真实值/占位对象。
     */
    private void setParam(int parameterIndex, Object value) {
        params.put(parameterIndex, collector.captureParameters() || value instanceof MaskedValue
                ? value : MaskedValue.of(value));
    }

    /**
     * 把按参数下标存储的 params 展开为从 0 开始按下标排列的数组（下标 1 对应数组 0）。
     * 无参数时返回空数组。
     */
    private Object[] snapshotParams() {
        if (params.isEmpty()) return new Object[0];
        int maxIndex = params.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
        Object[] snapshot = new Object[maxIndex];
        if (params.size() != maxIndex) java.util.Arrays.fill(snapshot, MaskedValue.ofType("unbound"));
        for (Map.Entry<Integer, Object> entry : params.entrySet()) {
            if (entry.getKey() > 0) snapshot[entry.getKey() - 1] = entry.getValue();
        }
        return snapshot;
    }

    // ==================== Statement 接口方法（普通 Statement 也走这里拦截） ====================

    /** 执行带 SQL 的查询 */
    @Override
    public ResultSet executeQuery(String sql) throws SQLException {
        long start = System.nanoTime();
        try {
            ResultSet rs = delegate.executeQuery(sql);
            recordExecute(sql, start, true, null, null);
            return rs;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行带 SQL 的更新 */
    @Override
    public int executeUpdate(String sql) throws SQLException {
        long start = System.nanoTime();
        try {
            int rows = delegate.executeUpdate(sql);
            recordExecute(sql, start, true, null, rows);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行带 SQL 的任意语句 */
    @Override
    public boolean execute(String sql) throws SQLException {
        long start = System.nanoTime();
        try {
            boolean result = delegate.execute(sql);
            recordExecute(sql, start, true, null, null);
            return result;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行带 SQL 的更新并指定自动生成主键策略 */
    @Override
    public int executeUpdate(String sql, int autoGeneratedKeys) throws SQLException {
        long start = System.nanoTime();
        try {
            int rows = delegate.executeUpdate(sql, autoGeneratedKeys);
            recordExecute(sql, start, true, null, rows);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行带 SQL 的任意语句并指定自动生成主键策略 */
    @Override
    public boolean execute(String sql, int autoGeneratedKeys) throws SQLException {
        long start = System.nanoTime();
        try {
            boolean result = delegate.execute(sql, autoGeneratedKeys);
            recordExecute(sql, start, true, null, null);
            return result;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    /** 执行带 SQL 的大更新，行数超过 int 上限时截断为 Integer.MAX_VALUE */
    @Override
    public long executeLargeUpdate(String sql) throws SQLException {
        long start = System.nanoTime();
        try {
            long rows = delegate.executeLargeUpdate(sql);
            recordExecute(sql, start, true, null, rows > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rows);
            return rows;
        } catch (SQLException e) {
            recordExecute(sql, start, false, e, null);
            throw e;
        }
    }

    // ==================== 参数设置方法（捕获参数值） ====================
    // 每个 setXxx 都先委托真实 Statement 设置参数，再通过 setParam 记录到本地 params：
    // - 基础类型/字符串/日期/对象等保留值（由 setParam 决定是否掩码为 MaskedValue）；
    // - 流、Blob、Clob、Array、Ref、RowId、SQLXML 等大对象只记录类型占位字符串，避免持有引用和复制数据。

    @Override public void setNull(int parameterIndex, int sqlType) throws SQLException { delegate.setNull(parameterIndex, sqlType); setParam(parameterIndex, null); }
    @Override public void setBoolean(int parameterIndex, boolean x) throws SQLException { delegate.setBoolean(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setByte(int parameterIndex, byte x) throws SQLException { delegate.setByte(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setShort(int parameterIndex, short x) throws SQLException { delegate.setShort(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setInt(int parameterIndex, int x) throws SQLException { delegate.setInt(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setLong(int parameterIndex, long x) throws SQLException { delegate.setLong(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setFloat(int parameterIndex, float x) throws SQLException { delegate.setFloat(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setDouble(int parameterIndex, double x) throws SQLException { delegate.setDouble(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setBigDecimal(int parameterIndex, BigDecimal x) throws SQLException { delegate.setBigDecimal(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setString(int parameterIndex, String x) throws SQLException { delegate.setString(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setBytes(int parameterIndex, byte[] x) throws SQLException { delegate.setBytes(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setDate(int parameterIndex, Date x) throws SQLException { delegate.setDate(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setTime(int parameterIndex, Time x) throws SQLException { delegate.setTime(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setTimestamp(int parameterIndex, Timestamp x) throws SQLException { delegate.setTimestamp(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setAsciiStream(int parameterIndex, InputStream x, int length) throws SQLException { delegate.setAsciiStream(parameterIndex, x, length); setParam(parameterIndex, MaskedValue.ofType("AsciiStream")); }
    @Override @SuppressWarnings("deprecation") public void setUnicodeStream(int parameterIndex, InputStream x, int length) throws SQLException { delegate.setUnicodeStream(parameterIndex, x, length); setParam(parameterIndex, MaskedValue.ofType("UnicodeStream")); }
    @Override public void setBinaryStream(int parameterIndex, InputStream x, int length) throws SQLException { delegate.setBinaryStream(parameterIndex, x, length); setParam(parameterIndex, MaskedValue.ofType("BinaryStream")); }
    @Override public void setObject(int parameterIndex, Object x) throws SQLException { delegate.setObject(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setObject(int parameterIndex, Object x, int targetSqlType) throws SQLException { delegate.setObject(parameterIndex, x, targetSqlType); setParam(parameterIndex, x); }
    @Override public void setObject(int parameterIndex, Object x, int targetSqlType, int scale) throws SQLException { delegate.setObject(parameterIndex, x, targetSqlType, scale); setParam(parameterIndex, x); }
    @Override public void setCharacterStream(int parameterIndex, Reader reader, int length) throws SQLException { delegate.setCharacterStream(parameterIndex, reader, length); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setRef(int parameterIndex, Ref x) throws SQLException { delegate.setRef(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("ref")); }
    @Override public void setBlob(int parameterIndex, Blob x) throws SQLException { delegate.setBlob(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("blob")); }
    @Override public void setClob(int parameterIndex, Clob x) throws SQLException { delegate.setClob(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("clob")); }
    @Override public void setArray(int parameterIndex, Array x) throws SQLException { delegate.setArray(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("array")); }
    @Override public void setDate(int parameterIndex, Date x, Calendar cal) throws SQLException { delegate.setDate(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setTime(int parameterIndex, Time x, Calendar cal) throws SQLException { delegate.setTime(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setTimestamp(int parameterIndex, Timestamp x, Calendar cal) throws SQLException { delegate.setTimestamp(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setURL(int parameterIndex, URL x) throws SQLException { delegate.setURL(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setRowId(int parameterIndex, RowId x) throws SQLException { delegate.setRowId(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("rowid")); }
    @Override public void setNString(int parameterIndex, String value) throws SQLException { delegate.setNString(parameterIndex, value); setParam(parameterIndex, value); }
    @Override public void setNCharacterStream(int parameterIndex, Reader value, long length) throws SQLException { delegate.setNCharacterStream(parameterIndex, value, length); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setNClob(int parameterIndex, NClob value) throws SQLException { delegate.setNClob(parameterIndex, value); setParam(parameterIndex, MaskedValue.ofType("nclob")); }
    @Override public void setClob(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setClob(parameterIndex, reader, length); setParam(parameterIndex, MaskedValue.ofType("clob")); }
    @Override public void setBlob(int parameterIndex, InputStream inputStream, long length) throws SQLException { delegate.setBlob(parameterIndex, inputStream, length); setParam(parameterIndex, MaskedValue.ofType("blob")); }
    @Override public void setNClob(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setNClob(parameterIndex, reader, length); setParam(parameterIndex, MaskedValue.ofType("nclob")); }
    @Override public void setSQLXML(int parameterIndex, SQLXML xmlObject) throws SQLException { delegate.setSQLXML(parameterIndex, xmlObject); setParam(parameterIndex, MaskedValue.ofType("sqlxml")); }
    @Override public void setAsciiStream(int parameterIndex, InputStream x, long length) throws SQLException { delegate.setAsciiStream(parameterIndex, x, length); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setBinaryStream(int parameterIndex, InputStream x, long length) throws SQLException { delegate.setBinaryStream(parameterIndex, x, length); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setCharacterStream(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setCharacterStream(parameterIndex, reader, length); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setAsciiStream(int parameterIndex, InputStream x) throws SQLException { delegate.setAsciiStream(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setBinaryStream(int parameterIndex, InputStream x) throws SQLException { delegate.setBinaryStream(parameterIndex, x); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setCharacterStream(int parameterIndex, Reader reader) throws SQLException { delegate.setCharacterStream(parameterIndex, reader); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setNCharacterStream(int parameterIndex, Reader value) throws SQLException { delegate.setNCharacterStream(parameterIndex, value); setParam(parameterIndex, MaskedValue.ofType("stream")); }
    @Override public void setClob(int parameterIndex, Reader reader) throws SQLException { delegate.setClob(parameterIndex, reader); setParam(parameterIndex, MaskedValue.ofType("clob")); }
    @Override public void setBlob(int parameterIndex, InputStream inputStream) throws SQLException { delegate.setBlob(parameterIndex, inputStream); setParam(parameterIndex, MaskedValue.ofType("blob")); }
    @Override public void setNClob(int parameterIndex, Reader reader) throws SQLException { delegate.setNClob(parameterIndex, reader); setParam(parameterIndex, MaskedValue.ofType("nclob")); }
    @Override public void setNull(int paramIndex, int sqlType, String typeName) throws SQLException { delegate.setNull(paramIndex, sqlType, typeName); setParam(paramIndex, null); }

    /** 清空真实语句参数的同时清空本地参数快照，避免下次执行错误复用 */
    @Override public void clearParameters() throws SQLException { delegate.clearParameters(); params.clear(); }

    // ==================== 其余委托方法（直接转发） ====================
    // 这些方法不涉及统计语义，原样转发给真实 Statement，保持 JDBC 行为完全一致。

    @Override public void close() throws SQLException { delegate.close(); }
    @Override public int getMaxFieldSize() throws SQLException { return delegate.getMaxFieldSize(); }
    @Override public void setMaxFieldSize(int max) throws SQLException { delegate.setMaxFieldSize(max); }
    @Override public int getMaxRows() throws SQLException { return delegate.getMaxRows(); }
    @Override public void setMaxRows(int max) throws SQLException { delegate.setMaxRows(max); }
    @Override public void setEscapeProcessing(boolean enable) throws SQLException { delegate.setEscapeProcessing(enable); }
    @Override public int getQueryTimeout() throws SQLException { return delegate.getQueryTimeout(); }
    @Override public void setQueryTimeout(int seconds) throws SQLException { delegate.setQueryTimeout(seconds); }
    @Override public void cancel() throws SQLException { delegate.cancel(); }
    @Override public SQLWarning getWarnings() throws SQLException { return delegate.getWarnings(); }
    @Override public void clearWarnings() throws SQLException { delegate.clearWarnings(); }
    @Override public void setCursorName(String name) throws SQLException { delegate.setCursorName(name); }
    @Override public ResultSet getResultSet() throws SQLException { return delegate.getResultSet(); }
    @Override public int getUpdateCount() throws SQLException { return delegate.getUpdateCount(); }
    @Override public boolean getMoreResults() throws SQLException { return delegate.getMoreResults(); }
    @Override public void setFetchDirection(int direction) throws SQLException { delegate.setFetchDirection(direction); }
    @Override public int getFetchDirection() throws SQLException { return delegate.getFetchDirection(); }
    @Override public void setFetchSize(int rows) throws SQLException { delegate.setFetchSize(rows); }
    @Override public int getFetchSize() throws SQLException { return delegate.getFetchSize(); }
    @Override public int getResultSetConcurrency() throws SQLException { return delegate.getResultSetConcurrency(); }
    @Override public int getResultSetType() throws SQLException { return delegate.getResultSetType(); }
    @Override public void addBatch(String sql) throws SQLException { delegate.addBatch(sql); }
    @Override public void clearBatch() throws SQLException { delegate.clearBatch(); batchParams.clear(); }
    @Override public Connection getConnection() throws SQLException { return delegate.getConnection(); }
    @Override public boolean getMoreResults(int current) throws SQLException { return delegate.getMoreResults(current); }
    @Override public ResultSet getGeneratedKeys() throws SQLException { return delegate.getGeneratedKeys(); }
    @Override public int executeUpdate(String sql, int[] columnIndexes) throws SQLException {
        long start = System.nanoTime();
        try { int rows = delegate.executeUpdate(sql, columnIndexes); recordExecute(sql, start, true, null, rows); return rows; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public boolean execute(String sql, int[] columnIndexes) throws SQLException {
        long start = System.nanoTime();
        try { boolean result = delegate.execute(sql, columnIndexes); recordExecute(sql, start, true, null, null); return result; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public int executeUpdate(String sql, String[] columnNames) throws SQLException {
        long start = System.nanoTime();
        try { int rows = delegate.executeUpdate(sql, columnNames); recordExecute(sql, start, true, null, rows); return rows; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public boolean execute(String sql, String[] columnNames) throws SQLException {
        long start = System.nanoTime();
        try { boolean result = delegate.execute(sql, columnNames); recordExecute(sql, start, true, null, null); return result; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public int getResultSetHoldability() throws SQLException { return delegate.getResultSetHoldability(); }
    @Override public boolean isClosed() throws SQLException { return delegate.isClosed(); }
    @Override public void setPoolable(boolean poolable) throws SQLException { delegate.setPoolable(poolable); }
    @Override public boolean isPoolable() throws SQLException { return delegate.isPoolable(); }
    @Override public void closeOnCompletion() throws SQLException { delegate.closeOnCompletion(); }
    @Override public boolean isCloseOnCompletion() throws SQLException { return delegate.isCloseOnCompletion(); }
    @Override public long getLargeUpdateCount() throws SQLException { return delegate.getLargeUpdateCount(); }
    @Override public void setLargeMaxRows(long max) throws SQLException { delegate.setLargeMaxRows(max); }
    @Override public long getLargeMaxRows() throws SQLException { return delegate.getLargeMaxRows(); }
    @Override public long[] executeLargeBatch() throws SQLException {
        long start = System.nanoTime();
        try { long[] rows = delegate.executeLargeBatch(); recordExecute(sql + " /* batch */", start, true, null, null); return rows; }
        catch (SQLException e) { recordExecute(sql + " /* batch */", start, false, e, null); throw e; }
        finally { batchParams.clear(); }
    }
    @Override public long executeLargeUpdate(String sql, int autoGeneratedKeys) throws SQLException {
        long start = System.nanoTime();
        try { long rows = delegate.executeLargeUpdate(sql, autoGeneratedKeys); recordExecute(sql, start, true, null, rows > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rows); return rows; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public long executeLargeUpdate(String sql, int[] columnIndexes) throws SQLException {
        long start = System.nanoTime();
        try { long rows = delegate.executeLargeUpdate(sql, columnIndexes); recordExecute(sql, start, true, null, rows > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rows); return rows; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public long executeLargeUpdate(String sql, String[] columnNames) throws SQLException {
        long start = System.nanoTime();
        try { long rows = delegate.executeLargeUpdate(sql, columnNames); recordExecute(sql, start, true, null, rows > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rows); return rows; }
        catch (SQLException e) { recordExecute(sql, start, false, e, null); throw e; }
    }
    @Override public ResultSetMetaData getMetaData() throws SQLException { return delegate.getMetaData(); }
    @Override public ParameterMetaData getParameterMetaData() throws SQLException { return delegate.getParameterMetaData(); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException { return delegate.unwrap(iface); }
    @Override public boolean isWrapperFor(Class<?> iface) throws SQLException { return delegate.isWrapperFor(iface); }
}