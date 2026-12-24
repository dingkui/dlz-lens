package com.dlz.demo.mapper;

import com.dlz.demo.entity.Product;
import org.apache.ibatis.annotations.Param;

public interface ProductMapper {

    Product findById(@Param("id") Integer id);

    /**
     * 条件扣库存：stock 不足时更新 0 行（返回值即库存是否充足）。
     */
    int reduceStock(@Param("id") Integer id, @Param("quantity") Integer quantity);

    int restoreStock(@Param("id") Integer id, @Param("quantity") Integer quantity);
}
