package com.dlz.lens.admin.analysis;

/**
 * 确定性诊断类型枚举：只由运行时证据派生。
 *
 * <p>包含 N+1、重复查询、慢 SQL/方法/HTTP/Redis、Redis 重复读、事务风险、长事务、回滚、错误。具体规则在 StoryCompiler/分析逻辑中产生，Finding 是证据摘要而不是完整根因结论。</p>
 */
public enum FindingKind {
    N_PLUS_ONE,
    REPEATED_QUERY,
    SLOW_SQL,
    SLOW_METHOD,
    SLOW_HTTP,
    SLOW_REDIS,
    REDIS_REPEATED_READ,
    TRANSACTION_RISK,
    LONG_TRANSACTION,
    ROLLBACK,
    ERROR
}
