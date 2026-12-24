package com.dlz.demo.controller;

import com.dlz.demo.mapper.DiagnosticMapper;
import com.dlz.demo.service.JdbcDemoService;
import com.dlz.demo.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 诊断场景演示：慢 SQL / SQL 错误 / HTTP 出站失败 / Web 500 / 嵌套事务 / 纯 JDBC。
 * <p>每个接口都对应 Lens 的一类诊断信号（SLOW 标签、error 记录、TX_HTTP_RISK、请求级异常等）。</p>
 */
@RestController
@RequestMapping("/api/demo")
public class DiagnosticController {

    private static final Logger log = LoggerFactory.getLogger(DiagnosticController.class);

    private final DiagnosticMapper diagnosticMapper;
    private final JdbcDemoService jdbcDemoService;
    private final OrderService orderService;
    private final RestTemplate restTemplate;

    public DiagnosticController(DiagnosticMapper diagnosticMapper, JdbcDemoService jdbcDemoService,
                                OrderService orderService, RestTemplate restTemplate) {
        this.diagnosticMapper = diagnosticMapper;
        this.jdbcDemoService = jdbcDemoService;
        this.orderService = orderService;
        this.restTemplate = restTemplate;
    }

    /**
     * 慢 SQL 演示：递归 CTE 计数，默认 600 万次迭代（触发 SLOW 标签，阈值默认 1000ms）。
     * <p>可通过 max 参数调节耗时：/api/demo/slow-sql?max=12000000</p>
     */
    @GetMapping("/slow-sql")
    public Map<String, Object> slowSql(@RequestParam(defaultValue = "6000000") long max) {
        long start = System.currentTimeMillis();
        long count = diagnosticMapper.slowCount(max);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("iterated", count);
        result.put("costMs", System.currentTimeMillis() - start);
        result.put("slowSqlThresholdMs", 1000);
        return result;
    }

    /**
     * SQL 错误演示（表不存在）：Lens 记录 SQL 级 error（errorType/errorMessage），
     * 这里 catch 后返回 200，便于对比"SQL 失败但请求成功"的场景。
     */
    @GetMapping("/sql-error")
    public Map<String, Object> sqlError() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            diagnosticMapper.selectFromMissingTable();
            result.put("unexpected", "竟然查到了");
        } catch (Exception e) {
            Throwable root = rootCause(e);
            log.warn("demo SQL failed; fallback response is used", root);
            result.put("errorType", root.getClass().getName());
            result.put("errorMessage", String.valueOf(root.getMessage()));
            result.put("sqlLevelErrorRecorded", true);
        }
        return result;
    }

    /**
     * SQL 错误演示（主键冲突）：向已存在主键插入，触发 UNIQUE constraint failed。
     */
    @GetMapping("/sql-error-dup")
    public Map<String, Object> sqlErrorDup() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            diagnosticMapper.insertUserWithFixedId(1, "Duplicate", 0);
            result.put("unexpected", "竟然插入成功");
        } catch (Exception e) {
            Throwable root = rootCause(e);
            result.put("errorType", root.getClass().getName());
            result.put("errorMessage", String.valueOf(root.getMessage()));
        }
        return result;
    }

    /**
     * HTTP 出站失败 + Web 500 双演示：调用本应用 /api/demo/boom（抛异常返回 500）。
     * <p>一次调用产生两个故事：boom 请求（请求级异常 + 500）与本请求（HTTP 出站失败事件）。</p>
     */
    @GetMapping("/http-error")
    public Map<String, Object> httpError() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            restTemplate.getForObject("http://localhost:8081/api/demo/boom", String.class);
            result.put("unexpected", "竟然成功了");
        } catch (HttpStatusCodeException e) {
            result.put("status", e.getRawStatusCode());
            result.put("httpOutboundRecordedAsFailed", true);
        }
        return result;
    }

    /** 请求级异常演示：直接抛出，产生 500 与请求故事中的 hasError。 */
    @GetMapping("/boom")
    public Map<String, Object> boom() {
        throw new IllegalStateException("演示：请求级异常（Web 500）");
    }

    /** 嵌套事务演示：外层只读事务 + 内层 REQUIRES_NEW 独立提交。 */
    @GetMapping("/tx-nested")
    public Map<String, Object> txNested(@RequestParam Integer userId) {
        return orderService.nestedTxDemo(userId);
    }

    /** 纯 JdbcTemplate 统计（无 MyBatis，caller 定位指向 JdbcDemoService）。 */
    @GetMapping("/jdbc-summary")
    public Map<String, Object> jdbcSummary() {
        return jdbcDemoService.summary();
    }

    /** 编程式事务 + 批量插入：BEGIN → 带批量标记的 INSERT × N → COMMIT。 */
    @GetMapping("/jdbc-batch")
    public Map<String, Object> jdbcBatch(@RequestParam(defaultValue = "10") int count) {
        int[] inserted = jdbcDemoService.batchInsertAuditLogs(count);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchSize", inserted.length);
        result.put("inserted", inserted.length);
        return result;
    }

    /** 热点 SQL 演示：同模式 SQL 执行 times 次（默认 12，超过 N+1 阈值 4）。 */
    @GetMapping("/hot-sql")
    public Map<String, Object> hotSql(@RequestParam(defaultValue = "12") int times) {
        long total = jdbcDemoService.hotSql(times);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("executions", times);
        result.put("total", total);
        return result;
    }

    /** 原生 JDBC 演示：DataSource → Connection → PreparedStatement 裸查询。 */
    @GetMapping("/raw-jdbc")
    public Map<String, Object> rawJdbc() throws Exception {
        String name = jdbcDemoService.rawJdbcQuery();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("userName", name);
        return result;
    }

    private static Throwable rootCause(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
