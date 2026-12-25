package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * SQL 参数：键值对结构，对应前端参数表格中的一行。
 *
 * <p>用于结构化地保存 PreparedStatement 中的参数值与类型，
 * 便于展示和回填可执行 SQL。参数可能被脱敏或替换为掩码值。</p>
 */
@Getter
@Setter
public class SqlParameter implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 参数值（统一转成字符串形式保存） */
    private String value;
    /** 参数类型（Java 类型简名，如 String/Integer/Long/Timestamp） */
    private String type;

    /** 供 Jackson 反序列化使用的无参构造器 */
    public SqlParameter() {
    }

    /**
     * 便捷构造器：创建带值与类型的参数。
     *
     * @param value 参数值（字符串形式）
     * @param type  参数类型简名
     */
    public SqlParameter(String value, String type) {
        this.value = value;
        this.type = type;
    }

    /**
     * 调试展示用字符串，例如 {@code 123 (Integer)}；
     * 类型为空时仅输出值。
     */
    @Override
    public String toString() {
        return type != null ? value + " (" + type + ")" : value;
    }
}