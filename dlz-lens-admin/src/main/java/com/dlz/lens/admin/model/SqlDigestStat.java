package com.dlz.lens.admin.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 热点 SQL 聚合统计 - 按归一化 SQL 模式（sqlDigest）聚合。
 * <p>用于识别热点 SQL：同模式 SQL 的执行次数、耗时分布、慢/错次数、示例调用者。</p>
 */
@Getter
@Setter
public class SqlDigestStat implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 归一化 SQL 模式（sqlDigest） */
    private String digest;
    /** 示例 SQL（首次出现的原始 SQL，截断展示） */
    private String sampleSql;
    /** 操作类型 SELECT/INSERT/UPDATE/DELETE/... */
    private String operationType;
    /** 执行次数 */
    private long count;
    /** 总耗时（毫秒） */
    private long totalCostMs;
    /** 最大耗时（毫秒） */
    private long maxCostMs;
    /** 平均耗时（毫秒） */
    private long avgCostMs;
    /** 慢 SQL 次数 */
    private long slowCount;
    /** 错误次数 */
    private long errorCount;
    /** 最近一次执行时间戳 */
    private long lastTimestamp;
    /** 示例调用者（类名.方法名） */
    private String caller;
    /** 是否疑似 N+1（同模式高频出现） */
    private boolean nPlusOneSuspected;

}
