package com.dlz.lens.protocol.model;

import lombok.Getter;

/**
 * 执行类型枚举 - 覆盖所有 IO 类型。
 *
 * <p>顶层分类：SQL / Redis / HTTP / MQ / MongoDB / ES / TX / METHOD / LOG，
 * 其中 SQL 下再细分 SELECT/INSERT/UPDATE/DELETE/OTHER_SQL 等细粒度操作类型。</p>
 *
 * <p>每个枚举值携带三个展示属性：</p>
 * <ul>
 *   <li>{@link #category}：顶层分类，用于分组统计；</li>
 *   <li>{@link #label}：中文/展示标签，用于前端显示；</li>
 *   <li>{@link #action}：动作语义（read/write/cache/rpc 等），用于分析读写下钻。</li>
 * </ul>
 * <p>用法：在构造 {@link EventRecord} 或调用采集接口时指定具体类型，
 * 并配合 {@code isSql()/isRedis()/...} 做快速类型判断。</p>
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

    /** 顶层分类名称，如 "SQL"、"Redis" */
    @Getter private final String category;
    /** 展示标签，如 "查询"、"插入" */
    @Getter private final String label;
    /** 动作语义，如 "read"、"write"、"rpc" */
    @Getter private final String action;

    ExecuteType(String category, String label, String action) {
        this.category = category;
        this.label = label;
        this.action = action;
    }

    /** 是否属于 SQL 大类（含通用/查询/插入/更新/删除/其他 SQL） */
    public boolean isSql() { return "SQL".equals(category); }
    /** 是否为 Redis 操作 */
    public boolean isRedis() { return this == REDIS; }
    /** 是否为 HTTP 调用 */
    public boolean isHttp() { return this == HTTP; }
    /** 是否为 MQ 消息操作 */
    public boolean isMq() { return this == MQ; }
    /** 是否为事务边界操作 */
    public boolean isTx() { return this == TX; }
    /** 是否为结构化日志事件 */
    public boolean isLog() { return this == LOG; }
}