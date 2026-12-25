package com.dlz.lens.admin.analysis;

import java.util.*;

/**
 * Story 验收服务：复用确定性 Story Diff，比较同一标签队列内匹配的观测，计算新增/变化规则并生成验收报告。
 *
 * <p>设计要点：比较前做可比性判断（构建、归一化版本、标签范围等）和最小样本/分布校验；缺失或不匹配时返回 INCONCLUSIVE 而非通过。</p>
 */
public class StoryAcceptanceService {
    public StoryAcceptanceReport evaluate(StoryCatalog catalog, StoryAcceptanceRequest request) {
        Objects.requireNonNull(catalog, "catalog");
        synchronized (catalog) { return evaluateLocked(catalog, request); }
    }
    private StoryAcceptanceReport evaluateLocked(StoryCatalog catalog, StoryAcceptanceRequest request) {
        Objects.requireNonNull(catalog, "catalog"); Objects.requireNonNull(request, "request"); request.validate();
        StoryAcceptanceReport report = new StoryAcceptanceReport(); report.setRequest(request);
        report.getNotes().add("Only COMPLETE finalized observations enter this report. Unobserved routes do not prove removal.");
        report.getNotes().add("P95 uses a bounded histogram: exact milliseconds through 1024 ms, then 5% exponential upper bounds. It is not a statistical significance test.");
        List<StoryRevision> left = scope(catalog.getRevisionsByBuild(request.getBeforeBuildId()), request.getFamilyId());
        List<StoryRevision> right = scope(catalog.getRevisionsByBuild(request.getAfterBuildId()), request.getFamilyId());
        report.setDiff(scopedDiff(catalog, left, right, request));
        Set<String> families = new TreeSet<>();
        for (StoryRevision revision : left) families.add(revision.getFamilyId());
        for (StoryRevision revision : right) families.add(revision.getFamilyId());
        if (families.isEmpty()) add(report, null, "EVIDENCE", "INCONCLUSIVE", "No observations match the selected builds and family", null, null, 0, 0, 0);
        for (String family : families) {
            List<StoryRevision> beforeRevisions = scope(left, family), afterRevisions = scope(right, family);
            StoryCohortMetrics before = aggregate(beforeRevisions, request), after = aggregate(afterRevisions, request);
            if (before.getObservationCount() < request.getMinSamples() || after.getObservationCount() < request.getMinSamples()) {
                String status = request.isFailOnUnobserved() && before.getObservationCount() > 0 && after.getObservationCount() == 0 ? "FAIL" : "INCONCLUSIVE";
                add(report, family, "MIN_SAMPLES", status, "Selected cohort needs at least " + request.getMinSamples() + " COMPLETE observations in each build; absent routes remain UNOBSERVED", before, after, before.getObservationCount(), after.getObservationCount(), request.getMinSamples());
                continue;
            }
            String mismatch = comparability(beforeRevisions, afterRevisions, request);
            if (mismatch != null) {
                add(report, family, "COMPARABILITY", "INCONCLUSIVE", mismatch, before, after, 0, 0, 0); continue;
            }
            check(report, family, "AVERAGE_DURATION_MS", before, after, before.getAverageDurationMs(), after.getAverageDurationMs(), Math.max(request.getDurationToleranceMs(), before.getAverageDurationMs() * request.getMaxAverageDurationIncreaseRatio()));
            check(report, family, "P95_DURATION_MS", before, after, before.getP95DurationMs(), after.getP95DurationMs(), Math.max(request.getDurationToleranceMs(), before.getP95DurationMs() * request.getMaxP95DurationIncreaseRatio()));
            check(report, family, "ERROR_RATE", before, after, before.getErrorRate(), after.getErrorRate(), request.getMaxErrorRateIncrease());
            check(report, family, "SQL_PER_REQUEST", before, after, metricAverage(before, "SQL.count"), metricAverage(after, "SQL.count"), request.getMaxSqlCountIncrease());
            check(report, family, "HTTP_PER_REQUEST", before, after, metricAverage(before, "HTTP.count"), metricAverage(after, "HTTP.count"), request.getMaxHttpCountIncrease());
            for (String finding : request.getForbiddenNewFindings()) {
                long oldCount = before.getFindingCounts().getOrDefault(finding, 0L), newCount = after.getFindingCounts().getOrDefault(finding, 0L);
                add(report, family, "NEW_FINDING:" + finding, oldCount == 0 && newCount > 0 ? "FAIL" : "PASS", "New diagnostic kind in the selected cohort", before, after, oldCount, newCount, 0);
            }
        }
        if (report.getResults().stream().anyMatch(result -> "FAIL".equals(result.getStatus()))) report.setStatus("FAIL");
        else if (report.getResults().stream().anyMatch(result -> "INCONCLUSIVE".equals(result.getStatus()))) report.setStatus("INCONCLUSIVE");
        return report;
    }
    private StoryDiff scopedDiff(StoryCatalog catalog, List<StoryRevision> before, List<StoryRevision> after, StoryAcceptanceRequest request) {
        StoryCatalogSnapshot snapshot = new StoryCatalogSnapshot();
        Set<String> typeIds = new HashSet<>(), familyIds = new HashSet<>();
        List<StoryRevision> revisions = new ArrayList<>();
        List<StoryRevision> source = new ArrayList<>(before); source.addAll(after);
        for (StoryRevision revision : source) {
            StoryCohortMetrics metrics = aggregate(Collections.singletonList(revision), request);
            if (metrics.getObservationCount() == 0) continue;
            StoryRevision scoped = new StoryRevision();
            scoped.setRevisionId(revision.getRevisionId()); scoped.setStoryTypeId(revision.getStoryTypeId()); scoped.setFamilyId(revision.getFamilyId()); scoped.setBuildId(revision.getBuildId());
            scoped.setAppName(revision.getAppName()); scoped.setNormalizerVersion(revision.getNormalizerVersion()); scoped.setImplementationHash(revision.getImplementationHash());
            scoped.setObservationCount(metrics.getObservationCount()); scoped.setErrorCount(metrics.getErrorCount()); scoped.setTotalDurationMs(metrics.getTotalDurationMs());
            scoped.setMetricTotals(new LinkedHashMap<>(metrics.getMetricTotals())); scoped.setFindingObservationCounts(new LinkedHashMap<>(metrics.getFindingObservationCounts()));
            scoped.setSourceAnchors(revision.getSourceAnchors()); revisions.add(scoped); typeIds.add(scoped.getStoryTypeId()); familyIds.add(scoped.getFamilyId());
            scoped.setStepSourceAnchors(revision.getStepSourceAnchors());
        }
        for (StoryType type : catalog.getTypes()) if (typeIds.contains(type.getStoryTypeId())) snapshot.getTypes().add(type);
        for (StoryFamily family : catalog.getFamilies()) if (familyIds.contains(family.getFamilyId())) snapshot.getFamilies().add(family);
        snapshot.setRevisions(revisions);
        StoryCatalog scopedCatalog = new StoryCatalog(); scopedCatalog.restore(snapshot);
        return new StoryDiffService().compare(scopedCatalog, request.getBeforeBuildId(), request.getAfterBuildId());
    }
    private String comparability(List<StoryRevision> before, List<StoryRevision> after, StoryAcceptanceRequest request) {
        if (!versions(before).equals(versions(after))) return "Normalizer versions differ";
        if (versions(before).contains("")) return "Normalizer version is unknown";
        if (versions(before).size() != 1) return "Multiple normalizer versions are mixed in one build";
        if (!apps(before).equals(apps(after)) || apps(before).contains("")) return "Application identities differ or are unknown";
        Set<String> beforeLabels = labels(before, request), afterLabels = labels(after, request);
        if (!beforeLabels.equals(afterLabels)) return "Scenario/input/environment cohorts differ; narrow the selection to matching labels";
        if (beforeLabels.size() > 1) return "Multiple input/environment cohorts are mixed; choose one cohort to avoid workload-distribution bias";
        for (StoryRevision revision : before) {
            if (revision.getCohortOverflowCount() > 0) return "Cohort capacity was exceeded; some observation labels are unavailable";
        }
        for (StoryRevision revision : after) {
            if (revision.getCohortOverflowCount() > 0) return "Cohort capacity was exceeded; some observation labels are unavailable";
        }
        for (StoryCohortMetrics cohort : selected(before, request)) {
            if (!validDistribution(cohort)) return "Before duration histogram or sample metrics are invalid or unavailable";
            if (cohort.getEnvironment().isEmpty()) return "Environment is unknown; set dlz.lens.environment or tag the scenario";
            if (!request.isAllowUnlabeled() && (cohort.getScenario().isEmpty() || cohort.getInputLabel().isEmpty())) return "Scenario and input labels are required; explicit allowUnlabeled permits an observational comparison";
        }
        for (StoryCohortMetrics cohort : selected(after, request)) if (!validDistribution(cohort)) return "After duration histogram or sample metrics are invalid or unavailable";
        return null;
    }
    private boolean validDistribution(StoryCohortMetrics cohort) {
        if (cohort.getObservationCount() < 1 || cohort.getErrorCount() < 0 || cohort.getErrorCount() > cohort.getObservationCount() || cohort.getTotalDurationMs() < 0) return false;
        long count = 0;
        try {
            for (Map.Entry<Long, Long> bucket : cohort.getDurationHistogram().entrySet()) {
                if (bucket.getKey() == null || bucket.getKey() < 0 || bucket.getValue() == null || bucket.getValue() < 0) return false;
                count = Math.addExact(count, bucket.getValue());
            }
        } catch (ArithmeticException overflow) { return false; }
        if (count != cohort.getObservationCount()) return false;
        for (Long value : cohort.getMetricTotals().values()) if (value == null || value < 0) return false;
        return true;
    }
    private Set<String> versions(List<StoryRevision> revisions) {
        Set<String> result = new TreeSet<>(); for (StoryRevision revision : revisions) result.add(value(revision.getNormalizerVersion())); return result;
    }
    private Set<String> apps(List<StoryRevision> revisions) {
        Set<String> result = new TreeSet<>(); for (StoryRevision revision : revisions) result.add(value(revision.getAppName())); return result;
    }
    private Set<String> labels(List<StoryRevision> revisions, StoryAcceptanceRequest request) {
        Set<String> result = new TreeSet<>();
        for (StoryCohortMetrics cohort : selected(revisions, request)) result.add(cohort.getScenario() + "|" + cohort.getInputLabel() + "|" + cohort.getEnvironment());
        return result;
    }
    private List<StoryCohortMetrics> selected(List<StoryRevision> revisions, StoryAcceptanceRequest request) {
        List<StoryCohortMetrics> result = new ArrayList<>();
        for (StoryRevision revision : revisions) for (StoryCohortMetrics cohort : revision.getCohorts().values()) {
            if (matches(request.getScenario(), cohort.getScenario()) && matches(request.getInputLabel(), cohort.getInputLabel()) && matches(request.getEnvironment(), cohort.getEnvironment())) result.add(cohort);
        }
        return result;
    }
    private boolean matches(String selector, String actual) { return selector == null || selector.isEmpty() || selector.equals(actual); }
    private List<StoryRevision> scope(List<StoryRevision> revisions, String family) {
        List<StoryRevision> result = new ArrayList<>(); for (StoryRevision revision : revisions) if (family == null || family.isEmpty() || family.equals(revision.getFamilyId())) result.add(revision); return result;
    }
    private StoryCohortMetrics aggregate(List<StoryRevision> revisions, StoryAcceptanceRequest request) {
        StoryCohortMetrics result = new StoryCohortMetrics(); for (StoryCohortMetrics cohort : selected(revisions, request)) result.merge(cohort); return result;
    }
    private double metricAverage(StoryCohortMetrics metrics, String key) { return (double) metrics.getMetricTotals().getOrDefault(key, 0L) / metrics.getObservationCount(); }
    private void check(StoryAcceptanceReport report, String family, String rule, StoryCohortMetrics before, StoryCohortMetrics after, double oldValue, double newValue, double allowance) {
        add(report, family, rule, newValue - oldValue > allowance + 1e-9 ? "FAIL" : "PASS", "Increase must not exceed the configured allowance", before, after, oldValue, newValue, allowance);
    }
    private void add(StoryAcceptanceReport report, String family, String rule, String status, String reason, StoryCohortMetrics before, StoryCohortMetrics after, double oldValue, double newValue, double allowance) {
        StoryAcceptanceReport.RuleResult result = new StoryAcceptanceReport.RuleResult(); result.setFamilyId(family); result.setRule(rule); result.setStatus(status); result.setReason(reason);
        result.setBeforeValue(oldValue); result.setAfterValue(newValue); result.setAllowedIncrease(allowance);
        result.setBeforeSamples(before == null ? 0 : before.getObservationCount()); result.setAfterSamples(after == null ? 0 : after.getObservationCount()); report.getResults().add(result);
    }
    private String value(String value) { return value == null ? "" : value; }
}
