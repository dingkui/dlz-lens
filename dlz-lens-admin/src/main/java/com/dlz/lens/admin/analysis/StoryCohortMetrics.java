package com.dlz.lens.admin.analysis;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 同标签观测队列的有界耗时直方图与指标聚合：记录观测数、错误数、耗时分布（累计桶）、P95/平均耗时、错误率，以及场景/输入/环境标签与 Finding 计数。
 *
 * <p>直方图有界保证内存可控，合并操作支持从多个队列汇总 P95。</p>
 */
@Getter
public class StoryCohortMetrics implements Serializable {
    private static final long serialVersionUID = 1L;
    private String scenario = "";
    private String inputLabel = "";
    private String environment = "";
    @Setter private long observationCount;
    @Setter private long errorCount;
    @Setter private long totalDurationMs;
    private Map<Long, Long> durationHistogram = new LinkedHashMap<>();
    private Map<String, Long> metricTotals = new LinkedHashMap<>();
    private Map<String, Long> findingCounts = new LinkedHashMap<>();
    private Map<String, Long> findingObservationCounts = new LinkedHashMap<>();

    public void observe(StoryObservation observation) {
        observationCount++;
        if (observation.isError()) errorCount++;
        long duration = Math.max(0, observation.getDurationMs());
        totalDurationMs += duration;
        long bucket = bucket(duration);
        durationHistogram.put(bucket, durationHistogram.getOrDefault(bucket, 0L) + 1);
        for (Map.Entry<String, Long> metric : observation.getMetrics().entrySet()) {
            metricTotals.put(metric.getKey(), metricTotals.getOrDefault(metric.getKey(), 0L) + metric.getValue());
        }
        for (StoryFinding finding : observation.getFindings()) {
            String kind = finding.getKind() == null ? "UNKNOWN" : finding.getKind().name();
            findingCounts.put(kind, findingCounts.getOrDefault(kind, 0L) + 1);
            if (finding.getKey() != null) findingObservationCounts.put(finding.getKey(), findingObservationCounts.getOrDefault(finding.getKey(), 0L) + 1);
        }
    }

    public void merge(StoryCohortMetrics other) {
        observationCount += other.observationCount; errorCount += other.errorCount; totalDurationMs += other.totalDurationMs;
        mergeCounts(durationHistogram, other.durationHistogram);
        mergeCounts(metricTotals, other.metricTotals);
        mergeCounts(findingCounts, other.findingCounts);
        mergeCounts(findingObservationCounts, other.findingObservationCounts);
    }
    private <K> void mergeCounts(Map<K, Long> target, Map<K, Long> source) {
        for (Map.Entry<K, Long> entry : source.entrySet()) target.put(entry.getKey(), target.getOrDefault(entry.getKey(), 0L) + entry.getValue());
    }
    static long bucket(long duration) {
        if (duration <= 1024) return duration;
        double index = Math.ceil(Math.log((double) duration / 1024) / Math.log(1.05));
        double upperBound = Math.ceil(1024 * Math.pow(1.05, index));
        return upperBound >= Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(duration, (long) upperBound);
    }
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public long getP95DurationMs() {
        long samples = durationHistogram.values().stream().mapToLong(Long::longValue).sum();
        if (samples == 0) return 0;
        long rank = (long) Math.ceil(samples * .95);
        long seen = 0;
        for (Map.Entry<Long, Long> entry : new java.util.TreeMap<>(durationHistogram).entrySet()) {
            seen += entry.getValue(); if (seen >= rank) return entry.getKey();
        }
        return 0;
    }
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public double getAverageDurationMs() { return observationCount == 0 ? 0 : (double) totalDurationMs / observationCount; }
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public double getErrorRate() { return observationCount == 0 ? 0 : (double) errorCount / observationCount; }
    public void setScenario(String value) { scenario = value == null ? "" : value; }
    public void setInputLabel(String value) { inputLabel = value == null ? "" : value; }
    public void setEnvironment(String value) { environment = value == null ? "" : value; }
    public void setDurationHistogram(Map<Long, Long> value) { durationHistogram = value == null ? new LinkedHashMap<>() : value; }
    public void setMetricTotals(Map<String, Long> value) { metricTotals = value == null ? new LinkedHashMap<>() : value; }
    public void setFindingCounts(Map<String, Long> value) { findingCounts = value == null ? new LinkedHashMap<>() : value; }
    public void setFindingObservationCounts(Map<String, Long> value) { findingObservationCounts = value == null ? new LinkedHashMap<>() : value; }
}
