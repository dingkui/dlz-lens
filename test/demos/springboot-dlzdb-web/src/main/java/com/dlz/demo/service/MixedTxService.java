package com.dlz.demo.service;

import com.dlz.db.DB;
import com.dlz.demo.entity.SaleOrder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;

/**
 * 混合事务演示 Bean：Spring @Transactional（外层）+ DB.tx.run（内层）。
 * <p>必须在独立 Bean 中（自调用不经过 Spring 事务代理）。
 * lens 故事中只有一组 BEGIN...ROLLBACK —— SpringTxExecutorAdapter 让 DB.tx
 * 参与外层 Spring 事务，内层异常时两层整体回滚。</p>
 */
@Service
public class MixedTxService {

    /**
     * 外层 Spring 事务内执行 INSERT，随后内层 DB.tx 再 INSERT 并抛异常。
     * 内层异常把事务标记为 rollback-only → 方法结束时两层一并回滚。
     */
    @Transactional
    public void outerWithDlzInner() {
        insertOrder("mixed-outer", 400.0);
        DB.tx.run(() -> {
            insertOrder("mixed-inner", 500.0);
            throw new IllegalStateException("内层 dlz-db 事务异常 → 两层整体回滚");
        });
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
