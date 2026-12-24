package com.dlz.demo.mapper;

import com.dlz.demo.entity.Order;
import com.dlz.demo.entity.OrderItem;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface OrderMapper {

    /** 创建订单主记录（回填自增 id） */
    int insert(Order order);

    /** 创建订单明细 */
    int insertItem(OrderItem item);

    List<Order> findByUserId(@Param("userId") Integer userId);

    /** N+1 演示：逐单查明细 */
    List<OrderItem> findItemsByOrderId(@Param("orderId") Integer orderId);

    int updateStatus(@Param("id") Integer id, @Param("status") String status);

    int deleteById(@Param("id") Integer id);

    int deleteItemsByOrderId(@Param("orderId") Integer orderId);

    /** 统计订单数（事务/查询演示用） */
    long countByUserId(@Param("userId") Integer userId);
}
