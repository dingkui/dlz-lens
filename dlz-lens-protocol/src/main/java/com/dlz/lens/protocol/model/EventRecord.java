package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 通用 IO 执行记录：描述一次 SQL/Redis/HTTP/MQ 等操作的完整事实，是整个协议最核心的数据模型。
 *
 * <p>主要分组：</p>
 * <ul>
 *   <li>基础标识：id、时间戳、类型、数据源、应用名等；</li>
 *   <li>SQL/命令内容：语句、参数、回填后的可执行 SQL、影响行数；</li>
 *   <li>执行结果：耗时、成败、异常信息与异常图、HTTP 元数据等；</li>
 *   <li>调用方定位：CallerInfo、Mapper 位置、完整调用栈、源码锚点；</li>
 *   <li>Trace 链路：Trace ID、故事实例 ID、分段 ID、因果父事件 ID、lane 等。</li>
 * </ul>
 * <p>反序列化时忽略未知字段（{@code @JsonIgnoreProperties(ignoreUnknown = true)}），
 * 以便协议向前兼容。实现 {@link Serializable} 支持本地队列缓存与传输。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class EventRecord implements Serializable {
    private static final long serialVersionUID = 1L;

    // ===================== 基础标识 =====================
    /** 全局唯一 ID（32 位无短横线 UUID 字符串形式，方便前端使用） */
    @Getter @Setter private String id;

    /** 记录创建时间戳（毫秒） */
    @Getter @Setter private long timestamp;
    /** 执行类型：SQL/Redis/HTTP/MQ 等顶层分类 */
    @Getter @Setter private ExecuteType type;
    /** 具体操作类型字符串：SELECT/INSERT/UPDATE/DELETE/BEGIN/COMMIT/ROLLBACK 等 */
    @Getter @Setter private String operationType;
    /** 数据源名称（多数据源场景下用于区分） */
    @Getter @Setter private String dataSourceName;
    /** 数据库/连接池的连接 ID */
    @Getter @Setter private String connectionId;
    /** 来源应用名称（跨应用传输时标识事件来自哪个应用） */
    @Getter @Setter private String appName;

    // ===================== SQL/命令内容 =====================
    /** 原始 SQL / Redis 命令 / HTTP URL */
    @Getter @Setter private String sql;

    /** 结构化参数列表（每个参数含值与类型） */
    @Getter @Setter private List<SqlParameter> parameters;
    /** 参数字符串形式（快速展示用） */
    @Getter @Setter private String params;

    /** 参数回填后的可执行 SQL（可能包含脱敏值） */
    @Getter @Setter private String boundSql;
    /** 影响行数 / 返回行数，-1 表示未知或不适用 */
    @Getter @Setter private int affectedRows = -1;

    // ===================== 执行结果 =====================
    /** 执行耗时（毫秒），-1 表示未知 */
    @Getter @Setter private long costMs = -1;
    /** 是否执行成功，默认 true */
    @Getter @Setter private boolean success = true;
    /** 失败时的异常消息 */
    @Getter @Setter private String errorMessage;
    /** 失败时的异常类型（类名） */
    @Getter @Setter private String errorType;
    /** HTTP 专用元信息；{@link #affectedRows} 仍只表示 SQL 行数 */
    @Getter @Setter private HttpDetails httpDetails;
    /** Redis Key 的加盐单向指纹；原始 Redis Key/Value 永不存储 */
    @Getter @Setter private String redisKeyFingerprint;
    /** 有界的异常图（含 cause 与 suppressed），进入采集队列前已脱敏 */
    @Getter @Setter private List<ExceptionDetail> exceptionDetails;
    /** 异常图是否发生截断 */
    @Getter @Setter private boolean exceptionTruncated;

    // ===================== 调用方定位（第一层护城河）=====================
    /** 业务代码调用位置（精确到行） */
    @Getter @Setter private CallerInfo caller;
    /** MyBatis Mapper 位置（由 mybatis 模块填充） */
    @Getter @Setter private MapperLocation mapperLocation;
    /** 完整调用栈 */
    @Getter @Setter private List<StackFrame> callStack;
    /** Caller V2：带角色、来源和置信度的源码证据集合 */
    @Getter @Setter private SourceAnchorSet sourceAnchors;
    /** 出站 HTTP 的框架语义归属者，例如 Feign 接口方法所属类 */
    @Getter @Setter private String frameworkOwner;
    /** 出站 HTTP 的框架语义归属方法，例如 Feign 接口方法名 */
    @Getter @Setter private String frameworkMethod;
    /** 出站 HTTP 的框架路由模板 */
    @Getter @Setter private String frameworkRouteTemplate;

    // ===================== Trace 链路（重放护城河）=====================
    /** 分布式 Trace ID；保留旧字段名用于协议兼容 */
    @Getter @Setter private String traceId;
    /** 一次入站请求在当前进程中的唯一故事实例 ID */
    @Getter @Setter private String storyInstanceId;
    /** 当前应用/进程片段 ID */
    @Getter @Setter private String segmentId;
    /** 因果父事件 ID；为空表示该事件是所在 lane 的根节点 */
    @Getter @Setter private String parentEventId;
    /** 最近一层包裹的方法事件 ID（与方法入口事件关联） */
    @Setter private String methodEventId;

    /**
     * 获取最近一层包裹的方法事件 ID，独立于同一 lane 上的前一个事件。
     *
     * <p>为 null 时不参与 JSON 序列化（{@code NON_NULL}），减少传输体积。</p>
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public String getMethodEventId() { return methodEventId; }
    /** 同一故事中的执行 lane；异步任务拥有独立 lane */
    @Getter @Setter private String laneId;
    /** 请求 URL（来自 RuntimeTraceContext） */
    @Getter @Setter private String requestUrl;
    /** 请求方法 GET/POST 等（来自 RuntimeTraceContext） */
    @Getter @Setter private String requestMethod;
    /** 在整条 trace 内的序号 */
    @Getter @Setter private int seqInTrace;
    /** 事务 ID；约定该值非空即代表处于事务中 */
    @Getter private String transactionId;
    /** 线程名 */
    @Getter @Setter private String threadName;
    /** 是否处于事务中（由 setTransactionId 自动同步维护） */
    @Getter @Setter private boolean inTransaction;

    /** 扩展标签列表，如 REDIS_WAIT_MS=... 等键值型标记 */
    @Getter @Setter private List<String> tags;

    /**
     * 默认构造器：初始化全局 ID、时间戳、当前线程名以及参数/调用栈的空集合，
     * 保证记录在后续填充前就是可用状态。
     */
    public EventRecord() {
        this.id = UUID.randomUUID().toString().replace("-", "");
        this.timestamp = System.currentTimeMillis();
        this.threadName = Thread.currentThread().getName();
        this.parameters = new ArrayList<>();
        this.callStack = new ArrayList<>();
    }

    // Jackson 便捷 getter（前端字段名兼容）
    /** 是否为错误事件（success 的取反），供 Jackson 序列化出 error 字段 */
    public boolean isError() { return !success; }

    /** 是否慢查询（别名，兼容 isSlow 调用） */

    /** 设置慢查询标记（别名，兼容 setSlow 调用） */

    /**
     * 追加一个 SQL 参数。
     *
     * @param value 参数值（会转成字符串，null 保留为 null）
     * @param type  参数类型简名；为空时自动从 value 的运行时类型推断，null 值推断为 "null"
     */
    public void addParameter(Object value, String type) {
        if (this.parameters == null) this.parameters = new ArrayList<>();
        SqlParameter p = new SqlParameter();
        p.setValue(value == null ? null : String.valueOf(value));
        p.setType(type != null ? type : (value == null ? "null" : value.getClass().getSimpleName()));
        this.parameters.add(p);
    }

    /**
     * 从参数数组批量设置 SqlParameter 列表
     * 由 JDBC 驱动在捕获 PreparedStatement 参数后调用
     */

    /**
     * 追加一个标签（去重）。tags 为 null 时自动初始化。
     *
     * @param tag 标签内容，如 "REDIS_WAIT_MS=100"
     */
    public void addTag(String tag) {
        if (tags == null) tags = new ArrayList<>();
        if (!tags.contains(tag)) tags.add(tag);
    }

    // ===================== Getters & Setters =====================

    /**
     * 设置事务 ID，并同步维护 {@link #inTransaction} 标记：
     * 事务 ID 非空视为处于事务中。
     */
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; this.inTransaction = transactionId != null; }

    /**
     * 判断当前事件是否为阻塞式 Redis 命令（会挂起线程等待结果的命令）。
     *
     * <p>覆盖 BLPOP/BRPOP/BRPOPLPUSH/BLMOVE/BZPOPMIN/BZPOPMAX/BLMPOP/BZMPOP。
     * 仅当类型为 REDIS 且操作类型匹配时返回 true。</p>
     */
    public boolean blockingRedisCommand() {
        if (getType() != ExecuteType.REDIS || getOperationType() == null) return false;
        switch (getOperationType().toUpperCase(java.util.Locale.ROOT)) {
            case "BLPOP": case "BRPOP": case "BRPOPLPUSH": case "BLMOVE":
            case "BZPOPMIN": case "BZPOPMAX": case "BLMPOP": case "BZMPOP":
                return true;
            default: return false;
        }
    }

    /**
     * 判断本事件是否超过慢阈值。
     *
     * <p>普通事件的耗时直接与阈值比较；阻塞式 Redis 命令会先扣除等待时间
     * （通过 REDIS_WAIT_MS= 标签记录的等待毫秒数），只有命令自身实际耗时超过
     * {@code max(500ms, wait/5)} 时才判定为慢，避免把“正常阻塞等待”误判为慢查询。</p>
     *
     * @param thresholdMs 慢阈值（毫秒）
     * @return true 表示判定为慢
     */
    public boolean exceedsSlowThreshold(long thresholdMs) {
        if (!blockingRedisCommand()) return getCostMs() >= 0 && getCostMs() >= thresholdMs;
        if (tags == null) return false;
        for (String tag : tags) {
            if (tag == null || !tag.startsWith("REDIS_WAIT_MS=")) continue;
            try {
                long wait = Long.parseLong(tag.substring("REDIS_WAIT_MS=".length()));
                return wait > 0 && getCostMs() - wait > Math.max(500L, wait / 5);
            } catch (NumberFormatException ignored) { return false; }
        }
        return false;
    }

    // ===== 内部处理字段 =====

}