package com.dlz.demo.service;

import com.dlz.demo.entity.Order;
import com.dlz.demo.entity.OrderItem;
import com.dlz.demo.entity.Product;
import com.dlz.demo.entity.User;
import com.dlz.demo.mapper.OrderMapper;
import com.dlz.demo.mapper.ProductMapper;
import com.dlz.demo.mapper.UserMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 订单复杂业务：演示单事务内多表读写、失败回滚、N+1、取消/删除、嵌套事务等组合场景。
 * <p>这些操作会被 DLZ Lens 记录为完整请求故事：BEGIN → 多条 SQL → COMMIT/ROLLBACK。</p>
 */
@Service
public class OrderService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final UserMapper userMapper;
    private final ProductMapper productMapper;
    private final OrderMapper orderMapper;
    private final UserService userService;
    private final JdbcTemplate jdbcTemplate;

    public OrderService(UserMapper userMapper, ProductMapper productMapper, OrderMapper orderMapper,
                        UserService userService, JdbcTemplate jdbcTemplate) {
        this.userMapper = userMapper;
        this.productMapper = productMapper;
        this.orderMapper = orderMapper;
        this.userService = userService;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 复杂下单流程（单事务内多表读写）：
     * <ol>
     *   <li>SELECT 用户（校验存在）</li>
     *   <li>逐项 SELECT 商品 + 条件 UPDATE 扣库存（库存不足直接抛异常回滚）</li>
     *   <li>INSERT 订单主记录（回填自增 id）</li>
     *   <li>逐项 INSERT 订单明细</li>
     *   <li>SELECT 用户订单列表 + 逐单 SELECT 明细（N+1 演示）</li>
     * </ol>
     */
    @Transactional
    public Order placeOrder(Integer userId, List<OrderItem> items) {
        Order order = doPlaceOrder(userId, items);
        // 返回前回查订单与明细（N+1 演示）
        return loadOrderWithItems(userId, order.getId());
    }

    /**
     * 失败下单演示：完整执行扣库存 + 建单后抛出异常，触发整体 ROLLBACK。
     * <p>故事视图中可看到 ROLLBACK 事件与请求级异常，且库存未被真正扣减。</p>
     */
    @Transactional
    public Order placeOrderAndFail(Integer userId, List<OrderItem> items) {
        Order order = doPlaceOrder(userId, items);
        throw new IllegalStateException("模拟下单失败：已扣库存并创建订单 " + order.getId()
                + "，事务将整体回滚（库存自动还原）");
    }

    /** 取消订单：逐项 UPDATE 还原库存 + DELETE 明细 + UPDATE 状态为 CANCELLED。 */
    @Transactional
    public Order cancelOrder(Integer orderId) {
        List<OrderItem> items = orderMapper.findItemsByOrderId(orderId);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("订单不存在或无明细: " + orderId);
        }
        for (OrderItem item : items) {
            productMapper.restoreStock(item.getProductId(), item.getQuantity());
        }
        orderMapper.deleteItemsByOrderId(orderId);
        orderMapper.updateStatus(orderId, "CANCELLED");
        Order order = new Order();
        order.setId(orderId);
        order.setStatus("CANCELLED");
        return order;
    }

    /** 删除订单：SELECT 明细校验 → DELETE 明细 → DELETE 主记录。 */
    @Transactional
    public void deleteOrder(Integer orderId) {
        List<OrderItem> items = orderMapper.findItemsByOrderId(orderId);
        if (items.isEmpty()) {
            throw new IllegalArgumentException("订单不存在或无明细: " + orderId);
        }
        orderMapper.deleteItemsByOrderId(orderId);
        orderMapper.deleteById(orderId);
    }

    /** 订单列表 + 明细（N+1 演示入口） */
    public List<Order> listOrdersWithItems(Integer userId) {
        return loadOrdersWithItems(userId);
    }

    /**
     * 嵌套事务演示：外层只读事务 + 内层 REQUIRES_NEW 独立写事务。
     * <p>Lens 记录两组事务边界：外层 BEGIN...COMMIT 与内层 BEGIN...COMMIT（不同 connectionId）。</p>
     * <p>SQLite WAL 快照隔离：外层事务内看不到内层已提交的修改，本身就是传播行为的直观证明。</p>
     */
    @Transactional(readOnly = true)
    public Map<String, Object> nestedTxDemo(Integer userId) {
        User before = userMapper.findById(userId);
        if (before == null) {
            throw new IllegalArgumentException("用户不存在: " + userId);
        }
        int updated = userService.bumpAgeInNewTx(userId, before.getAge() + 1);
        // 故意绕过 MyBatis 一级缓存（换 JdbcTemplate），但仍走外层事务同一连接 → WAL 快照下读到旧值
        Integer ageInOuterTx = jdbcTemplate.queryForObject(
                "SELECT age FROM t_user WHERE id = ?", Integer.class, userId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("beforeAge", before.getAge());
        result.put("rowsUpdatedInNewTx", updated);
        result.put("ageSeenInOuterTx", ageInOuterTx);
        result.put("outerTxSeesOldValue", !Integer.valueOf(before.getAge() + 1).equals(ageInOuterTx));
        return result;
    }

    private Order doPlaceOrder(Integer userId, List<OrderItem> items) {
        User user = userMapper.findById(userId);
        if (user == null) {
            throw new IllegalArgumentException("用户不存在: " + userId);
        }
        double amount = 0;
        for (OrderItem item : items) {
            Product product = productMapper.findById(item.getProductId());
            if (product == null) {
                throw new IllegalArgumentException("商品不存在: " + item.getProductId());
            }
            int updated = productMapper.reduceStock(item.getProductId(), item.getQuantity());
            if (updated == 0) {
                throw new IllegalStateException("库存不足: productId=" + item.getProductId());
            }
            item.setPrice(product.getPrice());
            amount += product.getPrice() * item.getQuantity();
        }
        Order order = new Order();
        order.setUserId(userId);
        order.setAmount(amount);
        order.setStatus("CREATED");
        order.setCreatedAt(LocalDateTime.now().format(TS));
        orderMapper.insert(order);
        for (OrderItem item : items) {
            item.setOrderId(order.getId());
            orderMapper.insertItem(item);
        }
        order.setItems(items);
        return order;
    }

    private Order loadOrderWithItems(Integer userId, Integer orderId) {
        Order result = null;
        for (Order order : loadOrdersWithItems(userId)) {
            if (orderId.equals(order.getId())) {
                result = order;
            }
        }
        return result;
    }

    private List<Order> loadOrdersWithItems(Integer userId) {
        List<Order> orders = orderMapper.findByUserId(userId);
        // 故意逐单查明细，触发 N+1 检测
        for (Order order : orders) {
            order.setItems(orderMapper.findItemsByOrderId(order.getId()));
        }
        return orders;
    }
}
