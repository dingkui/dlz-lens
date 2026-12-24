package com.dlz.lens.jdbc.proxy;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Savepoint;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JdbcProxyIntegrationTest {

    @Test
    void capturesPreparedStatementParametersByIndexAndOverwrite() throws Exception {
        CaptureConfig config = new CaptureConfig();
        config.setCaptureParameters(true);
        RecordingRuntime collector = new RecordingRuntime(config);
        collector.start();
        try {
            JdbcDataSource original = new JdbcDataSource();
            original.setURL("jdbc:h2:mem:lens-jdbc;DB_CLOSE_DELAY=-1");
            DataSource wrapped = ProxyDataSource.wrap(original, collector);

            try (Connection connection = wrapped.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("create table sample(id int primary key, name varchar(50))");
                try (PreparedStatement prepared = connection.prepareStatement(
                        "insert into sample(id, name) values (?, ?)")) {
                    prepared.setString(2, "first");
                    prepared.setInt(1, 7);
                    prepared.setString(2, "second");
                    assertEquals(1, prepared.executeUpdate());
                }
            }
        } finally {
            collector.stop();
        }

        List<CaptureRecord> records = collector.getEvidence().getLatest(10);
        CaptureRecord insert = records.stream()
                .filter(r -> "INSERT".equals(r.getOperationType()))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals("7", insert.getParameters().get(0).getValue());
        assertEquals("second", insert.getParameters().get(1).getValue());
        assertEquals(1, insert.getAffectedRows());
    }

    @Test
    void wrapperIsIdempotentAndSupportsUnwrap() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        JdbcDataSource original = new JdbcDataSource();
        DataSource wrapped = ProxyDataSource.wrap(original, collector);

        assertTrue(ProxyDataSource.isWrapped(wrapped));
        assertSame(wrapped, ProxyDataSource.wrap(wrapped, collector));
        assertTrue(wrapped.isWrapperFor(JdbcDataSource.class));
        assertSame(original, wrapped.unwrap(JdbcDataSource.class));
    }

    @Test
    void savepointRollbackKeepsTransactionAndAutoCommitTrueCompletesIt() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        RuntimeTraceContext context = new RuntimeTraceContext("trace-transaction");
        RuntimeTraceContext.bind(context);
        try {
            JdbcDataSource original = new JdbcDataSource();
            original.setURL("jdbc:h2:mem:lens-tx;DB_CLOSE_DELAY=-1");
            try (Connection connection = ProxyDataSource.wrap(original, collector).getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("create table tx_sample(id int primary key)");
                connection.setAutoCommit(false);
                String txId = context.getTransactionId();
                assertNotNull(txId);
                statement.executeUpdate("insert into tx_sample values (1)");
                Savepoint savepoint = connection.setSavepoint();
                statement.executeUpdate("insert into tx_sample values (2)");
                connection.rollback(savepoint);
                assertEquals(txId, context.getTransactionId(), "savepoint rollback must not end transaction");
                statement.executeUpdate("insert into tx_sample values (3)");
                connection.setAutoCommit(true);
                assertNull(context.getTransactionId(), "autoCommit=true performs an implicit commit");
            }
        } finally {
            RuntimeTraceContext.unbind();
            collector.stop();
        }

        List<CaptureRecord> records = collector.getEvidence().getByTraceId("trace-transaction");
        assertTrue(records.stream().anyMatch(r -> "BEGIN".equals(r.getOperationType())));
        assertTrue(records.stream().anyMatch(r -> "ROLLBACK_SAVEPOINT".equals(r.getOperationType())));
        assertTrue(records.stream().anyMatch(r -> "COMMIT".equals(r.getOperationType())));
    }
}
