package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.model.StoryCompleteness;
import org.junit.jupiter.api.Test;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Story 验收服务测试：验证匹配场景且证据充足时通过、平均达标但 P95 尾部回退被检出、样本不足/不完整/环境或归一化版本不同拒绝、按场景与输入过滤、未观测不等于移除或通过、额外查询与新诊断类型检出、直方图有界与分位上界报告、规则校验防空通过、旧目录缺少队列样本需新证据、损坏分布不能成为通过证据、缺少归一化版本返回 INCONCLUSIVE 而非异常。
 */
class StoryAcceptanceServiceTest {
    @Test void acceptsImprovedMatchedScenarioWithEnoughEvidence() {
        StoryCatalog catalog = new StoryCatalog();
        add(catalog, "before", 10, 100, 2, "ci", "normal", "n1");
        add(catalog, "after", 10, 90, 1, "ci", "normal", "n1");
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, rules());
        assertEquals("PASS", report.getStatus());
        assertEquals(10, report.getResults().get(0).getBeforeSamples());
    }
    @Test void detectsP95TailRegressionEvenWhenAverageRuleAllowsIt() {
        StoryCatalog catalog = new StoryCatalog();
        add(catalog, "before", 10, 10, 1, "ci", "normal", "n1");
        add(catalog, "after", 9, 10, 1, "ci", "normal", "n1");
        catalog.observe(observation("after-tail", "after", 1000, 1, "ci", "normal"), "n1");
        StoryAcceptanceRequest request = rules(); request.setMaxAverageDurationIncreaseRatio(100);
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, request);
        assertEquals("FAIL", report.getStatus());
        assertTrue(report.getResults().stream().anyMatch(item -> "P95_DURATION_MS".equals(item.getRule()) && "FAIL".equals(item.getStatus()) && item.getAfterValue() == 1000));
    }
    @Test void refusesTooFewOrIncompleteSamples() {
        StoryCatalog catalog = new StoryCatalog();
        add(catalog, "before", 10, 10, 1, "ci", "normal", "n1");
        add(catalog, "after", 9, 10, 1, "ci", "normal", "n1");
        StoryObservation incomplete = observation("incomplete", "after", 10, 1, "ci", "normal"); incomplete.setBaselineEligible(false); incomplete.setCompleteness(StoryCompleteness.PARTIAL);
        assertFalse(catalog.observe(incomplete, "n1"));
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
    }
    @Test void refusesDifferentEnvironmentAndNormalizer() {
        StoryCatalog catalog = new StoryCatalog();
        add(catalog, "before", 10, 10, 1, "prod", "normal", "n1");
        add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
        StoryCatalog other = new StoryCatalog();
        add(other, "before", 10, 10, 1, "ci", "normal", "n1"); add(other, "after", 10, 10, 1, "ci", "normal", "n2");
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(other, rules()).getStatus());
    }
    @Test void filtersScenarioAndInputWithoutMixingOtherWorkloads() {
        StoryCatalog catalog = new StoryCatalog();
        add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        add(catalog, "after", 20, 999, 30, "ci", "bulk", "n1");
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
        StoryAcceptanceRequest request = rules(); request.setScenario("normal"); request.setInputLabel("fixture-small");
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, request);
        assertEquals("PASS", report.getStatus()); assertEquals(10, report.getResults().get(0).getAfterSamples());
        assertEquals(10, report.getDiff().getChanges().get(0).getAfterAverageDurationMs());
        assertFalse(report.getDiff().getChanges().get(0).isMetricsChanged());
    }
    @Test void doesNotTreatUnobservedAsRemovedOrPassed() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1");
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, rules());
        assertEquals("INCONCLUSIVE", report.getStatus()); assertEquals(LineageKind.UNOBSERVED, report.getDiff().getChanges().get(0).getLineageKind());
    }
    @Test void catchesExtraQueriesAndNewDiagnosticKind() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 5, "ci", "normal", "n1");
        StoryObservation observation = observation("new-finding", "after", 10, 5, "ci", "normal");
        StoryFinding finding = new StoryFinding(); finding.setKind(FindingKind.N_PLUS_ONE); finding.setKey("N_PLUS_ONE|stable"); observation.getFindings().add(finding); catalog.observe(observation, "n1");
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, rules());
        assertTrue(report.getResults().stream().anyMatch(item -> "SQL_PER_REQUEST".equals(item.getRule()) && "FAIL".equals(item.getStatus())));
        assertTrue(report.getResults().stream().anyMatch(item -> "NEW_FINDING:N_PLUS_ONE".equals(item.getRule()) && "FAIL".equals(item.getStatus())));
    }
    @Test void boundsHistogramAndReportsUpperBoundQuantile() {
        StoryCohortMetrics metrics = new StoryCohortMetrics();
        for (int i = 0; i < 20000; i++) metrics.observe(observation("i" + i, "before", i, 1, "ci", "normal"));
        assertTrue(metrics.getDurationHistogram().size() < 1100);
        assertTrue(metrics.getP95DurationMs() >= 19000);
        assertTrue(metrics.getP95DurationMs() <= 32768);
    }
    @Test void validatesRulesAndAvoidsVacuousPass() {
        StoryAcceptanceRequest request = rules(); request.setMaxP95DurationIncreaseRatio(Double.NaN);
        assertThrows(IllegalArgumentException.class, () -> new StoryAcceptanceService().evaluate(new StoryCatalog(), request));
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(new StoryCatalog(), rules()).getStatus());
    }
    @Test void oldCatalogWithoutCohortSamplesNeedsNewEvidence() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        for (StoryRevision revision : catalog.getRevisions()) revision.getCohorts().clear();
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
    }
    @Test void corruptedDistributionCannotBecomePassingEvidence() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        catalog.getRevisionsByBuild("after").get(0).getCohorts().values().iterator().next().getDurationHistogram().clear();
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
    }
    @Test void missingNormalizerProducesInconclusiveReportInsteadOfException() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        for (StoryRevision revision : catalog.getRevisions()) revision.setNormalizerVersion(null);
        StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, rules()); assertEquals("INCONCLUSIVE", report.getStatus()); assertFalse(report.getDiff().isComparable());
    }
    @Test void observationalOptInStillRequiresKnownEnvironment() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "", "", "n1"); add(catalog, "after", 10, 10, 1, "", "", "n1");
        StoryAcceptanceRequest request = rules(); request.setAllowUnlabeled(true);
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, request).getStatus());
        StoryCatalog known = new StoryCatalog(); add(known, "before", 10, 10, 1, "ci", "", "n1"); add(known, "after", 10, 10, 1, "ci", "", "n1");
        assertEquals("PASS", new StoryAcceptanceService().evaluate(known, request).getStatus());
    }
    @Test void boundsCohortCardinalityAndRejectsMissingLabelEvidence() {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        for (int i = 0; i < 140; i++) catalog.observe(observation("extra-cohort-" + i, "before", 10, 1, "ci", "scenario" + i), "n1");
        StoryRevision revision = catalog.getRevisionsByBuild("before").get(0); assertEquals(128, revision.getCohorts().size()); assertTrue(revision.getCohortOverflowCount() > 0);
        StoryAcceptanceRequest request = rules(); request.setScenario("normal");
        assertEquals("INCONCLUSIVE", new StoryAcceptanceService().evaluate(catalog, request).getStatus());
    }
    @Test void liveCollectionAndAcceptanceReadConsistentMetrics() throws Exception {
        StoryCatalog catalog = new StoryCatalog(); add(catalog, "before", 10, 10, 1, "ci", "normal", "n1"); add(catalog, "after", 10, 10, 1, "ci", "normal", "n1");
        java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> collecting = writer.submit(() -> {
                for (int i = 0; i < 1000; i++) catalog.observe(observation("live-" + i, "after", 10, 1, "ci", "normal"), "n1");
            });
            for (int i = 0; i < 50; i++) assertEquals("PASS", new StoryAcceptanceService().evaluate(catalog, rules()).getStatus());
            collecting.get();
            assertEquals(1010, catalog.getRevisionsByBuild("after").get(0).getObservationCount());
        } finally { writer.shutdownNow(); }
    }
    private StoryAcceptanceRequest rules() {
        StoryAcceptanceRequest request = new StoryAcceptanceRequest(); request.setBeforeBuildId("before"); request.setAfterBuildId("after"); return request;
    }
    private void add(StoryCatalog catalog, String build, int count, long duration, long sqlCount, String environment, String scenario, String normalizer) {
        for (int i = 0; i < count; i++) catalog.observe(observation(build + "-" + scenario + "-" + i, build, duration, sqlCount, environment, scenario), normalizer);
    }
    static StoryObservation observation(String id, String buildId, long duration, long sqlCount, String environment, String scenario) {
        StoryObservation result = new StoryObservation(); result.setStoryInstanceId(id); result.setStoryTypeId("type-one"); result.setFamilyId("family");
        result.setFamilyKey("orders|HTTP|GET|/orders|OrderController.list"); result.setPathHash("p"); result.setVariantHash("v"); result.setImplementationHash("impl"); result.setOutcome("HTTP:2xx");
        result.setCanonicalTokens(Collections.singletonList("SQL|SELECT|select * from orders")); result.setBaselineEligible(true); result.setCompleteness(StoryCompleteness.COMPLETE); result.setDurationMs(duration); result.setObservedAt(System.currentTimeMillis());
        result.setEnvironment(environment); result.setScenario(scenario); result.setInputLabel("fixture-small"); result.getMetrics().put("SQL.count", sqlCount);
        BuildIdentity build = new BuildIdentity(); build.setBuildId(buildId); build.setAppName("orders"); build.setEnvironment(environment); result.setBuildIdentity(build); return result;
    }
}
