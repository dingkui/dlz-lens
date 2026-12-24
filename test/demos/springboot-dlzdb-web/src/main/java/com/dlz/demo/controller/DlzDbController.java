package com.dlz.demo.controller;

import com.dlz.db.DB;
import com.dlz.db.model.BatchResult;
import com.dlz.db.model.Order;
import com.dlz.db.model.Page;
import com.dlz.db.model.ResultMap;
import com.dlz.demo.entity.Customer;
import com.dlz.demo.entity.SaleOrder;
import com.dlz.demo.service.MixedTxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * dlz-db 全 API 场景演示：所有 DB.* 操作被 dlz-lens 采集（DataSource 包装层拦截）。
 * <p>每个接口对应 lens 的一类信号：分页双 SQL、逻辑删除改写、事务边界、N+1、慢 SQL、批量。</p>
 */
@RestController
@RequestMapping("/api/db")
public class DlzDbController {

    private static final Logger log = LoggerFactory.getLogger(DlzDbController.class);

    private final MixedTxService mixedTxService;

    public DlzDbController(MixedTxService mixedTxService) {
        this.mixedTxService = mixedTxService;
    }

    // ==================== 数据初始化 ====================

    /**
     * 初始化演示数据：DB.tx.run 编程式事务内 DELETE + INSERT（BEGIN → 多条 SQL → COMMIT）。
     * <p>幂等：每次先清空 customer / sale_order 再插入 3 客户 + 5 订单。</p>
     */
    @PostMapping("/seed")
    public Map<String, Object> seed() {
        DB.tx.run(() -> {
            DB.pojo.deleteWrapper(SaleOrder.class).execute();
            DB.pojo.deleteWrapper(Customer.class).execute();
            List<Customer> customers = new ArrayList<>();
            String[] names = {"Alice", "Bob", "Carol"};
            for (int i = 0; i < names.length; i++) {
                Customer c = new Customer();
                c.setName(names[i]);
                c.setPhone("1380000" + String.format("%04d", i));
                c.setDeleted(0);
                c.setCreateTime(new Date());
                DB.pojo.insert(c);
                customers.add(c);
            }
            String[] products = {"Keyboard", "Mouse", "Monitor", "Laptop", "Dock"};
            for (int i = 0; i < products.length; i++) {
                SaleOrder o = new SaleOrder();
                o.setCustomerId(customers.get(i % customers.size()).getId());
                o.setProduct(products[i]);
                o.setAmount(99.0 * (i + 1));
                o.setStatus("CREATED");
                o.setDeleted(0);
                o.setCreateTime(new Date());
                DB.pojo.insert(o);
            }
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("customers", DB.pojo.selectWrapper(Customer.class).count());
        result.put("orders", DB.pojo.selectWrapper(SaleOrder.class).count());
        return result;
    }

    // ==================== DB.pojo（Lambda Wrapper） ====================

    /** DB.pojo 条件查询：like + orderByDesc，一条参数化 SQL（caller 定位到本方法）。 */
    @GetMapping("/customers")
    public List<Customer> customers(@RequestParam(required = false) String name) {
        return DB.pojo.selectWrapper(Customer.class)
                .like(name != null && !name.isEmpty(), Customer::getName, name)
                .orderByDesc(Customer::getCreateTime)
                .queryBeanList();
    }

    /**
     * DB.pojo 分页：自动生成 COUNT + LIMIT 两条 SQL。
     * <p>lens 故事中可见两条 SQL（COUNT 先执行，>0 才查当页数据）。</p>
     */
    @GetMapping("/orders/page")
    public Page<SaleOrder> page(@RequestParam(defaultValue = "1") int pageNum,
                                @RequestParam(defaultValue = "3") int pageSize) {
        return DB.pojo.selectWrapper(SaleOrder.class)
                .orderByDesc(SaleOrder::getId)
                .page(Page.build(pageNum, pageSize))
                .queryBeanPage();
    }

    /**
     * N+1 演示：一次查订单列表，再逐单查客户（业务上应 JOIN，这里故意逐条）。
     */
    @GetMapping("/orders/n1")
    public List<Map<String, Object>> n1() {
        List<SaleOrder> orders = DB.pojo.selectWrapper(SaleOrder.class)
                .orderByAsc(SaleOrder::getId)
                .queryBeanList();
        List<Map<String, Object>> result = new ArrayList<>();
        for (SaleOrder order : orders) {
            Customer c = DB.pojo.selectWrapper(Customer.class)
                    .eq(Customer::getId, order.getCustomerId())
                    .queryBean();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("orderId", order.getId());
            row.put("product", order.getProduct());
            row.put("customer", c == null ? null : c.getName());
            result.add(row);
        }
        return result;
    }

    /**
     * 逻辑删除演示：实体含 deleted 字段 + dlz.db.logic-delete-field 配置，
     * DELETE 被改写为 UPDATE customer SET deleted=1 —— lens 记录的是真实执行的 UPDATE。
     * <p>删除后再查：SELECT 自动附加 deleted=0 过滤。</p>
     */
    @DeleteMapping("/customers/{id}")
    public Map<String, Object> logicDelete(@PathVariable Long id) {
        int rows = DB.pojo.deleteWrapper(Customer.class)
                .eq(Customer::getId, id)
                .execute();
        long visibleAfter = DB.pojo.selectWrapper(Customer.class)
                .eq(Customer::getId, id)
                .queryBeanList()
                .size();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deletedRows", rows);
        result.put("visibleAfterDelete", visibleAfter);
        result.put("note", "lens 中该 DELETE 记录为 UPDATE ... SET deleted=1（逻辑删除改写）");
        return result;
    }

    // ==================== 事务 ====================

    /** DB.tx.run 编程式事务：BEGIN → INSERT × 2 → COMMIT（单事务边界）。 */
    @GetMapping("/tx")
    public Map<String, Object> tx() {
        DB.tx.run(() -> {
            insertOrder("tx-order-1", 100.0);
            insertOrder("tx-order-2", 200.0);
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orders", DB.pojo.selectWrapper(SaleOrder.class).like(SaleOrder::getProduct, "tx-order-%").queryBeanList().size());
        return result;
    }

    /**
     * DB.tx.run 失败回滚：INSERT 成功后抛异常 → ROLLBACK，数据未落库。
     */
    @GetMapping("/tx-failed")
    public Map<String, Object> txFailed() {
        try {
            DB.tx.run(() -> {
                insertOrder("tx-fail-order", 300.0);
                throw new IllegalStateException("模拟 dlz-db 事务失败：INSERT 已执行，将整体回滚");
            });
        } catch (Exception e) {
            log.warn("demo transaction rolled back as expected", e);
            long count = DB.pojo.selectWrapper(SaleOrder.class)
                    .eq(SaleOrder::getProduct, "tx-fail-order")
                    .queryBeanList()
                    .size();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("rollbackMessage", e.getMessage());
            result.put("rowsAfterRollback", count);
            return result;
        }
        throw new AssertionError("不应到达这里");
    }

    /**
     * Spring @Transactional（外层）+ DB.tx.run（内层）混合事务：
     * <p>SpringTxExecutorAdapter 让 DB.tx 参与外层 Spring 事务 —— 内层异常时两层整体回滚。
     * lens 故事中只有一组 BEGIN...ROLLBACK（同一物理事务）。</p>
     * <p>事务方法在独立 Bean（MixedTxService）中：内层异常把外层事务标记为 rollback-only，
     * 即使这里 catch 了异常，外层 INSERT 也会在事务结束时一并回滚。</p>
     */
    @GetMapping("/tx-mixed")
    public Map<String, Object> txMixed() {
        try {
            mixedTxService.outerWithDlzInner();
        } catch (Exception e) {
            // 事务已结束（回滚），此处查询在事务外执行，验证两层均未落库
            long outerCount = DB.pojo.selectWrapper(SaleOrder.class)
                    .eq(SaleOrder::getProduct, "mixed-outer")
                    .queryBeanList()
                    .size();
            long innerCount = DB.pojo.selectWrapper(SaleOrder.class)
                    .eq(SaleOrder::getProduct, "mixed-inner")
                    .queryBeanList()
                    .size();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("message", e.getMessage());
            result.put("outerRowsAfterRollback", outerCount);
            result.put("innerRowsAfterRollback", innerCount);
            result.put("note", "@Transactional 与 DB.tx 同一物理事务，两层整体回滚");
            return result;
        }
        throw new AssertionError("不应到达这里");
    }

    // ==================== DB.sql / DB.jdbc / DB.batch ====================

    /** DB.sql 内联 SQL（#{} 参数占位）：customer 与 sale_order 关联统计。 */
    @GetMapping("/sql")
    public List<ResultMap> sql(@RequestParam(defaultValue = "0") int minId) {
        return DB.sql.selectWrapper(
                        "SELECT c.name, COUNT(o.id) AS orderCount, SUM(o.amount) AS totalAmount "
                                + "FROM customer c LEFT JOIN sale_order o ON o.customer_id = c.id "
                                + "WHERE c.deleted = 0 AND c.id > #{minId} GROUP BY c.name ORDER BY c.name")
                .addPara("minId", minId)
                .queryList();
    }

    /**
     * 慢 SQL 演示：DB.jdbc 执行递归 CTE（默认 600 万次迭代），触发 SLOW 标签。
     * <p>注意：WITH 开头的语句会被 DB.sql 当作预设 sqlKey，故此处用 DB.jdbc（? 占位）。</p>
     */
    @GetMapping("/slow-sql")
    public Map<String, Object> slowSql(@RequestParam(defaultValue = "6000000") long max) {
        long start = System.currentTimeMillis();
        Long count = DB.jdbc.selectWrapper(
                        "WITH RECURSIVE cnt(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM cnt WHERE x < ?) "
                                + "SELECT COUNT(*) FROM cnt", max)
                .queryLong();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("iterated", count);
        result.put("costMs", System.currentTimeMillis() - start);
        result.put("slowSqlThresholdMs", 1000);
        return result;
    }

    /**
     * DB.batch 批量插入：INSERT 走 JdbcTemplate.batchUpdate，
     * lens 记录为带批量标记的 INSERT。
     */
    @PostMapping("/batch")
    public Map<String, Object> batch(@RequestParam(defaultValue = "20") int count) {
        List<SaleOrder> orders = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            SaleOrder o = new SaleOrder();
            o.setCustomerId(1L);
            o.setProduct("batch-item-" + i);
            o.setAmount(10.0 * i);
            o.setStatus("CREATED");
            o.setDeleted(0);
            o.setCreateTime(new Date());
            orders.add(o);
        }
        BatchResult result = DB.batch.insert(orders);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("batchSize", count);
        body.put("totalItems", result.totalItems());
        body.put("knownAffectedRows", result.knownAffectedRows());
        body.put("success", result.isSuccess());
        return body;
    }

    /** DB.jdbc 原生 JDBC：少参数快速 SQL（? 占位）。 */
    @GetMapping("/jdbc")
    public List<ResultMap> jdbc(@RequestParam(defaultValue = "1") Long customerId) {
        return DB.jdbc.selectWrapper(
                        "SELECT id, product, amount FROM sale_order WHERE customer_id = ? AND deleted = 0", customerId)
                .queryList();
    }

    /**
     * DB.table 无实体操作：按表名 + ResultMap（Ge 动态表风格），
     * 分页 + 排序（Order.desc）→ lens 记录 COUNT + LIMIT 两条 SQL。
     */
    @GetMapping("/table")
    public Page<ResultMap> table(@RequestParam(defaultValue = "1") int page,
                                 @RequestParam(defaultValue = "5") int size) {
        return DB.table.selectWrapper("sale_order")
                .eq("deleted", 0)
                .page(Page.build(page, size, Order.desc("id")))
                .queryPage();
    }

    private void insertOrder(String product, double amount) {
        SaleOrder o = new SaleOrder();
        o.setCustomerId(1L);
        o.setProduct(product);
        o.setAmount(amount);
        o.setStatus("CREATED");
        o.setDeleted(0);
        o.setCreateTime(new Date());
        DB.pojo.insert(o);
    }
}
