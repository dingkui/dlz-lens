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
 * 通用 IO 执行记录 - 一条 SQL/Redis/HTTP/MQ 操作
 * 这是最核心的数据模型
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class EventRecord implements Serializable {
    private static final long serialVersionUID = 1L;

    // ===================== 基础标识 =====================
    /** 全局唯一 ID（字符串形式，方便前端） */
    @Getter @Setter private String id;

    /** 记录时间戳（毫秒） */
    @Getter @Setter private long timestamp;
    /** 执行类型 */
    @Getter @Setter private ExecuteType type;
    /** SQL 操作类型字符串：SELECT/INSERT/UPDATE/DELETE/BEGIN/COMMIT/ROLLBACK */
    @Getter @Setter private String operationType;
    /** 数据源名称（多数据源时区分） */
    @Getter @Setter private String dataSourceName;
    /** 连接 ID */
    @Getter @Setter private String connectionId;
    /** 来源应用名称（跨应用传输时标识事件来自哪个应用） */
    @Getter @Setter private String appName;

    // ===================== SQL/命令内容 =====================
    /** 原始 SQL / Redis 命令 / HTTP URL */
    @Getter @Setter private String sql;

    /** 参数列表（结构化） */
    @Getter @Setter private List<SqlParameter> parameters;
    /** 参数字符串形式（快速展示用） */
    @Getter @Setter private String params;

    /** 参数回填后的可执行 SQL */
    @Getter @Setter private String boundSql;
    /** 影响行数 / 返回行数 */
    @Getter @Setter private int affectedRows = -1;

    // ===================== 执行结果 =====================
    /** 执行耗时（毫秒） */
    @Getter @Setter private long costMs = -1;
    /** 是否成功 */
    @Getter @Setter private boolean success = true;
    /** 异常信息（失败时） */
    @Getter @Setter private String errorMessage;
    /** 异常类型 */
    @Getter @Setter private String errorType;
    /** HTTP-specific metadata; affectedRows remains a SQL row count. */
    @Getter @Setter private HttpDetails httpDetails;
    /** Salted one-way key fingerprint; raw Redis keys and values are never stored. */
    @Getter @Setter private String redisKeyFingerprint;
    /** Bounded exception graph, sanitized before entering the collector queue. */
    @Getter @Setter private List<ExceptionDetail> exceptionDetails;
    @Getter @Setter private boolean exceptionTruncated;

    // ===================== 调用方定位（第一层护城河）=====================
    /** 业务代码调用位置 */
    @Getter @Setter private CallerInfo caller;
    /** MyBatis Mapper 位置（mybatis 模块填充） */
    @Getter @Setter private MapperLocation mapperLocation;
    /** 完整调用栈 */
    @Getter @Setter private List<StackFrame> callStack;
    /** Caller V2：带角色、来源和置信度的源码证据。 */
    @Getter @Setter private SourceAnchorSet sourceAnchors;
    /** Framework semantic owner for outbound HTTP, e.g. Feign interface method. */
    @Getter @Setter private String frameworkOwner;
    @Getter @Setter private String frameworkMethod;
    @Getter @Setter private String frameworkRouteTemplate;

    // ===================== Trace 链路（重放护城河）=====================
    /** 分布式 Trace ID；保留旧字段名用于协议兼容。 */
    @Getter @Setter private String traceId;
    /** 一次入站请求在当前进程中的唯一故事实例 ID。 */
    @Getter @Setter private String storyInstanceId;
    /** 当前应用/进程片段 ID。 */
    @Getter @Setter private String segmentId;
    /** 因果父事件 ID；为空表示 lane 根节点。 */
    @Getter @Setter private String parentEventId;
    @Setter private String methodEventId;

    /** Nearest enclosing method, independent of the previous event on this lane. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public String getMethodEventId() { return methodEventId; }
    /** 同一故事中的执行 lane，异步任务拥有独立 lane。 */
    @Getter @Setter private String laneId;
    /** 请求 URL（来自 RuntimeTraceContext） */
    @Getter @Setter private String requestUrl;
    /** 请求方法 GET/POST（来自 RuntimeTraceContext） */
    @Getter @Setter private String requestMethod;
    /** 在 trace 内的序号 */
    @Getter @Setter private int seqInTrace;
    /** 事务 ID */
    @Getter private String transactionId;
    /** 线程名 */
    @Getter @Setter private String threadName;
    /** 是否在事务中 */
    @Getter @Setter private boolean inTransaction;

    @Getter @Setter private List<String> tags;

    public EventRecord() {
        this.id = UUID.randomUUID().toString().replace("-", "");
        this.timestamp = System.currentTimeMillis();
        this.threadName = Thread.currentThread().getName();
        this.parameters = new ArrayList<>();
        this.callStack = new ArrayList<>();
    }

    // Jackson 便捷 getter（前端字段名兼容）
    public boolean isError() { return !success; }

    /** 是否慢查询（别名，兼容 isSlow 调用） */

    /** 设置慢查询标记（别名，兼容 setSlow 调用） */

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

    public void addTag(String tag) {
        if (tags == null) tags = new ArrayList<>();
        if (!tags.contains(tag)) tags.add(tag);
    }

    // ===================== Getters & Setters =====================

    public void setTransactionId(String transactionId) { this.transactionId = transactionId; this.inTransaction = transactionId != null; }

    public boolean blockingRedisCommand() {
        if (getType() != ExecuteType.REDIS || getOperationType() == null) return false;
        switch (getOperationType().toUpperCase(java.util.Locale.ROOT)) {
            case "BLPOP": case "BRPOP": case "BRPOPLPUSH": case "BLMOVE":
            case "BZPOPMIN": case "BZPOPMAX": case "BLMPOP": case "BZMPOP":
                return true;
            default: return false;
        }
    }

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
