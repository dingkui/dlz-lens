package com.dlz.demo.entity;

import com.dlz.db.core.anno.IdType;
import com.dlz.db.core.anno.TableId;
import com.dlz.db.core.anno.TableName;

import java.util.Date;

/**
 * 客户实体（dlz-db 注解）。
 * <ol>
 *   <li>@TableName 指定表名；@TableId(type = AUTO) 对 SQLite 走 last_insert_rowid 回填</li>
 *   <li>含 deleted 字段 + dlz.db.logic-delete-field 配置 → 逻辑删除（DELETE 改写为 UPDATE）</li>
 *   <li>启动时 helper.auto-update=true 自动建表（DDL 被 lens 采集，见 records 列表）</li>
 * </ol>
 */
@TableName("customer")
public class Customer {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String phone;

    private Integer deleted;

    private Date createTime;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }
    public Date getCreateTime() { return createTime; }
    public void setCreateTime(Date createTime) { this.createTime = createTime; }
}
