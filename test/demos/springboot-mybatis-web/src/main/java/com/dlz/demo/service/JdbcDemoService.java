package com.dlz.demo.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 JDBC 场景演示：不经过 MyBatis，直接使用 JdbcTemplate / 原生 JDBC。
 * <p>与 MyBatis 采集的差异：无 mapperLocation，调用方定位只来自调用栈（JdbcDemoService.java:行号）。</p>
 */
@Service
public class JdbcDemoService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final DataSource dataSource;

    public JdbcDemoService(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                           DataSource dataSource) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.dataSource = dataSource;
    }

    /** 纯 JdbcTemplate 多表统计（caller 定位直接指向本类） */
    public Map<String, Object> summary() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("users", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_user", Long.class));
        result.put("products", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_product", Long.class));
        result.put("orders", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_order", Long.class));
        result.put("auditLogs", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_audit_log", Long.class));
        return result;
    }

    /**
     * 编程式事务 + 批量插入：TransactionTemplate 显式开启事务（BEGIN），
     * JdbcTemplate.batchUpdate 走 executeBatch，Lens 记录为带 batch 标记的 INSERT。
     */
    public int[] batchInsertAuditLogs(int count) {
        List<Object[]> batch = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            batch.add(new Object[]{"DEMO", "批量写入 #" + i});
        }
        int[] inserted = transactionTemplate.execute(status ->
                jdbcTemplate.batchUpdate("INSERT INTO t_audit_log (action, detail) VALUES (?, ?)", batch));
        return inserted == null ? new int[0] : inserted;
    }

    /**
     * 热点 SQL 演示：同一条归一化 SQL（仅参数不同）执行 times 次。
     * <p>同一个请求内触发 N+1 检测；跨请求在 Lens 的热点统计（SqlDigest）中聚合。</p>
     * <p>注意：JdbcTemplate 不经过 MyBatis 一级缓存，每次都是真实执行。</p>
     */
    public long hotSql(int times) {
        long total = 0;
        for (int i = 0; i < times; i++) {
            Long c = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_user WHERE id = ?", Long.class, (i % 3) + 1);
            if (c != null) {
                total += c;
            }
        }
        return total;
    }

    /**
     * 原生 JDBC 演示：DataSource.getConnection() → PreparedStatement → executeQuery。
     * <p>最底层采集路径，验证不经任何 ORM/模板的裸 SQL 同样被 Lens 记录。</p>
     */
    public String rawJdbcQuery() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement ps = connection.prepareStatement("SELECT name FROM t_user WHERE id = ?")) {
            ps.setInt(1, 1);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
