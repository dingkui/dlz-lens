package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * SQL 参数 - 键值对结构，对应前端参数表格
 */
@Getter
@Setter
public class SqlParameter implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 参数值（字符串形式） */
    private String value;
    /** 参数类型（Java 类型简名，如 String/Integer/Long/Timestamp） */
    private String type;

    public SqlParameter() {
    }

    public SqlParameter(String value, String type) {
        this.value = value;
        this.type = type;
    }

    @Override
    public String toString() {
        return type != null ? value + " (" + type + ")" : value;
    }
}
