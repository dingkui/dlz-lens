package com.dlz.demo.controller;

import com.dlz.demo.entity.Order;
import com.dlz.demo.entity.OrderItem;
import com.dlz.demo.service.OrderService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 订单复杂操作：一次请求覆盖 SELECT/UPDATE/INSERT/DELETE、事务提交/回滚、N+1。
 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    /**
     * 复杂下单：单事务内"查用户 → 查商品 → 条件扣库存 → 建单 → 建明细 → 回查（N+1）"。
     * <p>请求体示例：{"userId":1,"items":[{"productId":1,"quantity":2},{"productId":3,"quantity":1}]}</p>
     */
    @PostMapping("/place")
    public Order place(@RequestBody PlaceOrderRequest request) {
        return orderService.placeOrder(request.getUserId(), request.getItems());
    }

    /**
     * 失败下单：完整执行扣库存与建单后抛异常 → 整体 ROLLBACK。
     * <p>返回 500；故事视图出现 ROLLBACK 事件与异常信息，且库存未实际扣减。</p>
     */
    @PostMapping("/place-failed")
    public Order placeFailed(@RequestBody PlaceOrderRequest request) {
        return orderService.placeOrderAndFail(request.getUserId(), request.getItems());
    }

    /** 订单列表 + 逐单明细（N+1 演示）。 */
    @GetMapping("/list")
    public List<Order> list(@RequestParam Integer userId) {
        return orderService.listOrdersWithItems(userId);
    }

    /** 取消订单：逐项 UPDATE 还原库存 + DELETE 明细 + UPDATE 状态。 */
    @PostMapping("/{id}/cancel")
    public Order cancel(@PathVariable Integer id) {
        return orderService.cancelOrder(id);
    }

    /** 删除订单：DELETE 明细 + DELETE 主记录。 */
    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable Integer id) {
        orderService.deleteOrder(id);
        return java.util.Collections.singletonMap("deleted", id);
    }

    /** 下单请求体 */
    public static class PlaceOrderRequest {
        private Integer userId;
        private List<OrderItem> items;

        public Integer getUserId() { return userId; }
        public void setUserId(Integer userId) { this.userId = userId; }
        public List<OrderItem> getItems() { return items; }
        public void setItems(List<OrderItem> items) { this.items = items; }
    }
}
