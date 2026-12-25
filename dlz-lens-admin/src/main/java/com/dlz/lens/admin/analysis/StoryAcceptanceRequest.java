package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Story 验收规则请求：显式列出前后构建、范围过滤（family/场景/标签/环境）、最小样本数、平均/P95 耗时增幅上限、错误率/SQL/HTTP 数量增幅上限及禁止新增的 Finding 类型。
 *
 * <p>阈值语义是“增量”而非绝对差；{@link #validate()} 在评估前强制校验合法性，保证报告可复现。</p>
 */
@Getter
@Setter
public class StoryAcceptanceRequest {
    private String beforeBuildId;
    private String afterBuildId;
    private String familyId;
    private String scenario;
    private String inputLabel;
    private String environment;
    private int minSamples = 10;
    private double maxAverageDurationIncreaseRatio = .20;
    private double maxP95DurationIncreaseRatio = .20;
    private long durationToleranceMs = 5;
    private double maxErrorRateIncrease = 0;
    private double maxSqlCountIncrease = 0;
    private double maxHttpCountIncrease = 0;
    private boolean allowUnlabeled;
    private boolean failOnUnobserved;
    private List<String> forbiddenNewFindings = new ArrayList<>(Arrays.asList("N_PLUS_ONE", "TRANSACTION_RISK", "LONG_TRANSACTION", "ROLLBACK", "REDIS_REPEATED_READ"));

    public void validate() {
        if (beforeBuildId == null || beforeBuildId.trim().isEmpty() || afterBuildId == null || afterBuildId.trim().isEmpty())
            throw new IllegalArgumentException("Both build IDs are required");
        if (beforeBuildId.equals(afterBuildId)) throw new IllegalArgumentException("Select two distinct builds");
        if (minSamples < 1 || minSamples > 1000000 || durationToleranceMs < 0)
            throw new IllegalArgumentException("minSamples must be 1..1000000 and durationToleranceMs must be nonnegative");
        for (double value : new double[]{maxAverageDurationIncreaseRatio, maxP95DurationIncreaseRatio, maxErrorRateIncrease, maxSqlCountIncrease, maxHttpCountIncrease})
            if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Thresholds must be finite and nonnegative");
        if (maxErrorRateIncrease > 1) throw new IllegalArgumentException("Error rate increase must be 0..1");
        ObservationLabels.validate(scenario); ObservationLabels.validate(inputLabel); ObservationLabels.validate(environment);
        if (forbiddenNewFindings == null) forbiddenNewFindings = new ArrayList<>();
        for (String kind : forbiddenNewFindings) {
            try { FindingKind.valueOf(kind); }
            catch (RuntimeException invalid) { throw new IllegalArgumentException("Unknown diagnostic kind: " + kind); }
        }
    }
}
