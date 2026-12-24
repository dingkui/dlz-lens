package com.dlz.lens.protocol.model;

import lombok.Getter;

/**
 * 执行类型枚举 - 覆盖所有 IO 类型
 * 顶层分类：SQL / REDIS / HTTP / MQ，SQL 下有细粒度操作类型
 */
public enum ExecuteType {
    /** 通用 SQL（无法确定具体操作类型时使用） */
    SQL("SQL", "SQL", "sql"),
    /** SQL 查询 */
    SELECT("SQL", "查询", "read"),
    /** SQL 插入 */
    INSERT("SQL", "插入", "write"),
    /** SQL 更新 */
    UPDATE("SQL", "更新", "write"),
    /** SQL 删除 */
    DELETE("SQL", "删除", "write"),
    /** 其他 SQL（DDL、SET 等） */
    OTHER_SQL("SQL", "其他", "other"),
    /** Redis 命令 */
    REDIS("Redis", "Redis", "cache"),
    /** HTTP 调用 */
    HTTP("HTTP", "HTTP", "rpc"),
    /** MQ 消息 */
    MQ("MQ", "消息", "mq"),
    /** MongoDB */
    MONGO("MongoDB", "Mongo", "nosql"),
    /** Elasticsearch */
    ES("ES", "ES", "search"),
    /** 事务边界 */
    TX("TX", "事务", "tx"),
    /** 方法入口（Service/Controller） */
    METHOD("METHOD", "方法", "method"),
    /** 与当前故事关联的结构化日志模板 */
    LOG("LOG", "日志", "log");

    @Getter private final String category;
    @Getter private final String label;
    @Getter private final String action;

    ExecuteType(String category, String label, String action) {
        this.category = category;
        this.label = label;
        this.action = action;
    }

    public boolean isSql() { return "SQL".equals(category); }
    public boolean isRedis() { return this == REDIS; }
    public boolean isHttp() { return this == HTTP; }
    public boolean isMq() { return this == MQ; }
    public boolean isTx() { return this == TX; }
    public boolean isLog() { return this == LOG; }
}
