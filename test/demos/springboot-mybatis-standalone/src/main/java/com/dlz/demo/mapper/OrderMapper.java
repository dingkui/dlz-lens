package com.dlz.demo.mapper;

import com.dlz.demo.model.OrderRow;
import org.apache.ibatis.annotations.Select;

public interface OrderMapper {
    @Select("select id, customer, amount from demo_order where id = #{id}")
    OrderRow findById(long id);
}
