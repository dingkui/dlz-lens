package com.dlz.demo.service;

import com.dlz.demo.mapper.SysMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 模拟 dlz-admin PRD A.6.1 的 Ge 动态表 CRUD：
 * <p>表名来自 admin_code 配置（查库取得），SQL 通过 JdbcTemplate 参数化执行，无拼接注入。</p>
 * <p>Lens 故事：SELECT admin_code → 动态 SELECT COUNT → 动态 SELECT LIMIT/OFFSET（3 条 SQL 组合）。</p>
 */
@Service
public class GeCrudService {

    /** 表名白名单（防注入：admin_code 被篡改时拒绝执行） */
    private static final Set<String> ALLOWED_TABLES = new HashSet<>(java.util.Arrays.asList(
            "business_todo", "business_employee"));

    private final SysMapper sysMapper;
    private final JdbcTemplate jdbcTemplate;

    public GeCrudService(SysMapper sysMapper, JdbcTemplate jdbcTemplate) {
        this.sysMapper = sysMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 动态表分页列表（PRD A.6.1：GET /api/ge/{code}/list）：
     * <ol>
     *   <li>SELECT admin_code 取表名（配置驱动）</li>
     *   <li>SELECT COUNT(*) 动态分页总数</li>
     *   <li>SELECT ... LIMIT ? OFFSET ? 参数化分页</li>
     * </ol>
     */
    public Map<String, Object> page(String code, int page, int size) {
        String table = resolveTable(code);
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        java.util.List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT * FROM " + table + " LIMIT ? OFFSET ?", size, (page - 1) * size);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", code);
        result.put("table", table);
        result.put("total", total);
        result.put("page", page);
        result.put("size", size);
        result.put("records", records);
        return result;
    }

    /**
     * 动态表新增（PRD A.6.1：POST /api/ge/{code}）：INSERT 参数化，表名白名单校验。
     */
    public Map<String, Object> create(String code, Map<String, Object> body) {
        String table = resolveTable(code);
        if ("business_todo".equals(table)) {
            jdbcTemplate.update("INSERT INTO business_todo (title, done) VALUES (?, ?)",
                    String.valueOf(body.get("title")),
                    body.get("done") == null ? 0 : Integer.valueOf(String.valueOf(body.get("done"))));
        } else if ("business_employee".equals(table)) {
            jdbcTemplate.update("INSERT INTO business_employee (name, dept_id, salary) VALUES (?, ?, ?)",
                    String.valueOf(body.get("name")),
                    body.get("deptId") == null ? 1 : Integer.valueOf(String.valueOf(body.get("deptId"))),
                    body.get("salary") == null ? 0.0 : Double.valueOf(String.valueOf(body.get("salary"))));
        } else {
            throw new IllegalArgumentException("不支持的动态表: " + table);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", code);
        result.put("table", table);
        result.put("created", body);
        return result;
    }

    /** 表名越权演示（PRD A.6.1 验收：无 SQL 注入风险）：admin_code 未配置的 code 直接拒绝。 */
    public Map<String, Object> rejectUnknownTable(String code) {
        Map<String, Object> config = sysMapper.findCodeConfig(code);
        if (config == null) {
            throw new IllegalArgumentException("admin_code 未配置: " + code + "（表名校验失败，无注入风险）");
        }
        String table = String.valueOf(config.get("tableName"));
        if (!ALLOWED_TABLES.contains(table)) {
            throw new IllegalArgumentException("表 " + table + " 不在白名单，拒绝执行");
        }
        return config;
    }

    private String resolveTable(String code) {
        Map<String, Object> config = sysMapper.findCodeConfig(code);
        if (config == null) {
            throw new IllegalArgumentException("admin_code 未配置: " + code);
        }
        String table = String.valueOf(config.get("tableName"));
        if (!ALLOWED_TABLES.contains(table)) {
            throw new IllegalArgumentException("表 " + table + " 不在白名单，拒绝执行");
        }
        return table;
    }
}
