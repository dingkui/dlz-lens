package com.dlz.lens.admin.feature;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.storage.InMemoryStorage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 事务风险检测测试：验证事务内 HTTP 被标记、事务外 HTTP 不标记、按语句数或耗时识别大事务、小事务不标记，以及事务记录辅助。
 */
class TransactionRiskTest {

    @Test
    void httpInsideTransactionFlagged() {
        InMemoryStorage storage = new InMemoryStorage(100, 50);

        SqlRecord http = new SqlRecord();
        http.setTransactionId("tx-1");
        http.setType(ExecuteType.HTTP);
        http.setOperationType("HTTP");
        http.setSql("GET http://localhost:8080/api/orders");
        http.setCostMs(10);
        storage.record(http);

        SqlRecord stored = storage.getLatest(1).get(0);
        assertTrue(hasTag(stored, "TX_HTTP_RISK"));
        assertNotNull(stored.getIssues());
        assertTrue(stored.getIssues().get(0).contains("事务内调用HTTP"));
    }

    @Test
    void httpOutsideTransactionNotFlagged() {
        InMemoryStorage storage = new InMemoryStorage(100, 50);

        SqlRecord http = new SqlRecord();
        http.setType(ExecuteType.HTTP);
        http.setOperationType("HTTP");
        http.setSql("GET http://localhost:8080/api/orders");
        http.setCostMs(10);
        storage.record(http);

        SqlRecord stored = storage.getLatest(1).get(0);
        assertFalse(hasTag(stored, "TX_HTTP_RISK"));
    }

    @Test
    void largeTxByStatementCountFlagged() {
        AdminProcessingConfig config = new AdminProcessingConfig();
        config.setLargeTxStatementCount(3);
        InMemoryStorage storage = new InMemoryStorage(config);

        recordTx(storage, "tx-1", 3);

        SqlRecord commit = findOp(storage, "COMMIT");
        assertTrue(hasTag(commit, "TX_LARGE"));
        assertTrue(commit.getIssues().get(0).contains("大事务"));
    }

    @Test
    void largeTxByDurationFlagged() {
        AdminProcessingConfig config = new AdminProcessingConfig();
        config.setLargeTxDurationMs(10);
        InMemoryStorage storage = new InMemoryStorage(config);

        SqlRecord begin = new SqlRecord();
        begin.setTransactionId("tx-1");
        begin.setOperationType("BEGIN");
        begin.setType(ExecuteType.TX);
        begin.setTimestamp(System.currentTimeMillis() - 100);
        storage.record(begin);

        SqlRecord commit = new SqlRecord();
        commit.setTransactionId("tx-1");
        commit.setOperationType("COMMIT");
        commit.setType(ExecuteType.TX);
        commit.setTimestamp(System.currentTimeMillis());
        storage.record(commit);

        SqlRecord stored = findOp(storage, "COMMIT");
        assertTrue(hasTag(stored, "TX_LARGE"));
    }

    @Test
    void smallTxNotFlagged() {
        AdminProcessingConfig config = new AdminProcessingConfig();
        config.setLargeTxStatementCount(10);
        InMemoryStorage storage = new InMemoryStorage(config);

        recordTx(storage, "tx-1", 2);

        SqlRecord commit = findOp(storage, "COMMIT");
        assertFalse(hasTag(commit, "TX_LARGE"));
    }

    private static void recordTx(InMemoryStorage storage, String txId, int statements) {
        SqlRecord begin = new SqlRecord();
        begin.setTransactionId(txId);
        begin.setOperationType("BEGIN");
        begin.setType(ExecuteType.TX);
        storage.record(begin);

        for (int i = 0; i < statements; i++) {
            SqlRecord s = new SqlRecord();
            s.setTransactionId(txId);
            s.setType(ExecuteType.SELECT);
            s.setOperationType("SELECT");
            s.setSql("SELECT * FROM t WHERE id = " + i);
            s.setCostMs(1);
            storage.record(s);
        }

        SqlRecord commit = new SqlRecord();
        commit.setTransactionId(txId);
        commit.setOperationType("COMMIT");
        commit.setType(ExecuteType.TX);
        storage.record(commit);
    }

    private static boolean hasTag(SqlRecord r, String tag) {
        return r.getTags() != null && r.getTags().contains(tag);
    }

    private static SqlRecord findOp(InMemoryStorage storage, String op) {
        List<SqlRecord> all = storage.getLatest(100);
        return all.stream()
                .filter(r -> op.equals(r.getOperationType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到 " + op + " 记录"));
    }
}
