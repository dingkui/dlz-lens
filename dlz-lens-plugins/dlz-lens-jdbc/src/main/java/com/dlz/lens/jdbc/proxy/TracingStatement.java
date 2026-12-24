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
 * PreparedStatement 代理 - 拦截 execute/executeQuery/executeUpdate
 * 记录 SQL、参数、耗时、行数
 */
public class TracingStatement implements PreparedStatement {

    private final PreparedStatement delegate;
    private final String sql;
    private final CaptureService collector;
    private final MapperLocation mapperLocation;
    private final Map<Integer, Object> params = new TreeMap<>();
    private final List<Object[]> batchParams = new ArrayList<>();

    TracingStatement(PreparedStatement delegate, String sql, CaptureService collector) {
        this.delegate = delegate;
        this.sql = sql;
        this.collector = collector;
        Object location = SemanticContext.getMapperLocation();
        this.mapperLocation = location instanceof MapperLocation ? (MapperLocation) location : null;
    }

    private ExecuteType detectType(String sql) {
        if (sql == null) return ExecuteType.OTHER_SQL;
        String s = sql.trim().toUpperCase();
        if (s.startsWith("SELECT") || s.startsWith("WITH") || s.startsWith("SHOW") || s.startsWith("DESCRIBE")) return ExecuteType.SELECT;
        if (s.startsWith("INSERT")) return ExecuteType.INSERT;
        if (s.startsWith("UPDATE")) return ExecuteType.UPDATE;
        if (s.startsWith("DELETE")) return ExecuteType.DELETE;
        return ExecuteType.OTHER_SQL;
    }

    private void recordExecute(String executedSql, long startNanos, boolean success, Throwable error, Integer affectedRows) {
        try {
            CaptureRecord record = collector.newRecord(detectType(executedSql), executedSql, 3);
            record.setParamArray(snapshotParams());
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

    @Override
    public void addBatch() throws SQLException {
        delegate.addBatch();
        batchParams.add(snapshotParams());
    }

    private void setParam(int parameterIndex, Object value) {
        params.put(parameterIndex, collector.captureParameters() || value instanceof MaskedValue
                ? value : MaskedValue.of(value));
    }

    private Object[] snapshotParams() {
        if (params.isEmpty()) return new Object[0];
        int maxIndex = params.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
        Object[] snapshot = new Object[maxIndex];
        for (Map.Entry<Integer, Object> entry : params.entrySet()) {
            if (entry.getKey() > 0) snapshot[entry.getKey() - 1] = entry.getValue();
        }
        return snapshot;
    }

    // ==================== Statement 接口方法（普通 Statement 也走这里拦截） ====================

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
    @Override public void setCharacterStream(int parameterIndex, Reader reader, int length) throws SQLException { delegate.setCharacterStream(parameterIndex, reader, length); setParam(parameterIndex, "[stream]"); }
    @Override public void setRef(int parameterIndex, Ref x) throws SQLException { delegate.setRef(parameterIndex, x); setParam(parameterIndex, "[ref]"); }
    @Override public void setBlob(int parameterIndex, Blob x) throws SQLException { delegate.setBlob(parameterIndex, x); setParam(parameterIndex, "[blob]"); }
    @Override public void setClob(int parameterIndex, Clob x) throws SQLException { delegate.setClob(parameterIndex, x); setParam(parameterIndex, "[clob]"); }
    @Override public void setArray(int parameterIndex, Array x) throws SQLException { delegate.setArray(parameterIndex, x); setParam(parameterIndex, "[array]"); }
    @Override public void setDate(int parameterIndex, Date x, Calendar cal) throws SQLException { delegate.setDate(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setTime(int parameterIndex, Time x, Calendar cal) throws SQLException { delegate.setTime(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setTimestamp(int parameterIndex, Timestamp x, Calendar cal) throws SQLException { delegate.setTimestamp(parameterIndex, x, cal); setParam(parameterIndex, x); }
    @Override public void setURL(int parameterIndex, URL x) throws SQLException { delegate.setURL(parameterIndex, x); setParam(parameterIndex, x); }
    @Override public void setRowId(int parameterIndex, RowId x) throws SQLException { delegate.setRowId(parameterIndex, x); setParam(parameterIndex, "[rowid]"); }
    @Override public void setNString(int parameterIndex, String value) throws SQLException { delegate.setNString(parameterIndex, value); setParam(parameterIndex, value); }
    @Override public void setNCharacterStream(int parameterIndex, Reader value, long length) throws SQLException { delegate.setNCharacterStream(parameterIndex, value, length); setParam(parameterIndex, "[stream]"); }
    @Override public void setNClob(int parameterIndex, NClob value) throws SQLException { delegate.setNClob(parameterIndex, value); setParam(parameterIndex, "[nclob]"); }
    @Override public void setClob(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setClob(parameterIndex, reader, length); setParam(parameterIndex, "[clob]"); }
    @Override public void setBlob(int parameterIndex, InputStream inputStream, long length) throws SQLException { delegate.setBlob(parameterIndex, inputStream, length); setParam(parameterIndex, "[blob]"); }
    @Override public void setNClob(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setNClob(parameterIndex, reader, length); setParam(parameterIndex, "[nclob]"); }
    @Override public void setSQLXML(int parameterIndex, SQLXML xmlObject) throws SQLException { delegate.setSQLXML(parameterIndex, xmlObject); setParam(parameterIndex, "[sqlxml]"); }
    @Override public void setAsciiStream(int parameterIndex, InputStream x, long length) throws SQLException { delegate.setAsciiStream(parameterIndex, x, length); setParam(parameterIndex, "[stream]"); }
    @Override public void setBinaryStream(int parameterIndex, InputStream x, long length) throws SQLException { delegate.setBinaryStream(parameterIndex, x, length); setParam(parameterIndex, "[stream]"); }
    @Override public void setCharacterStream(int parameterIndex, Reader reader, long length) throws SQLException { delegate.setCharacterStream(parameterIndex, reader, length); setParam(parameterIndex, "[stream]"); }
    @Override public void setAsciiStream(int parameterIndex, InputStream x) throws SQLException { delegate.setAsciiStream(parameterIndex, x); setParam(parameterIndex, "[stream]"); }
    @Override public void setBinaryStream(int parameterIndex, InputStream x) throws SQLException { delegate.setBinaryStream(parameterIndex, x); setParam(parameterIndex, "[stream]"); }
    @Override public void setCharacterStream(int parameterIndex, Reader reader) throws SQLException { delegate.setCharacterStream(parameterIndex, reader); setParam(parameterIndex, "[stream]"); }
    @Override public void setNCharacterStream(int parameterIndex, Reader value) throws SQLException { delegate.setNCharacterStream(parameterIndex, value); setParam(parameterIndex, "[stream]"); }
    @Override public void setClob(int parameterIndex, Reader reader) throws SQLException { delegate.setClob(parameterIndex, reader); setParam(parameterIndex, "[clob]"); }
    @Override public void setBlob(int parameterIndex, InputStream inputStream) throws SQLException { delegate.setBlob(parameterIndex, inputStream); setParam(parameterIndex, "[blob]"); }
    @Override public void setNClob(int parameterIndex, Reader reader) throws SQLException { delegate.setNClob(parameterIndex, reader); setParam(parameterIndex, "[nclob]"); }
    @Override public void setNull(int paramIndex, int sqlType, String typeName) throws SQLException { delegate.setNull(paramIndex, sqlType, typeName); setParam(paramIndex, null); }

    // clearParameters 需要清空 params
    @Override public void clearParameters() throws SQLException { delegate.clearParameters(); params.clear(); }

    // ==================== 其余委托方法（直接转发） ====================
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
