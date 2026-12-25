package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.model.StoryCompleteness;
import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.protocol.model.SourceAnchorRole;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Story 差异服务测试：验证实现变化与行为变化分离、同类型计数/发现/来源变化可被报告、差异定位使用所选构建来源而非首次观测、以及步骤来源锚点比较。
 */
class StoryDiffServiceTest {
    @Test
    void separatesImplementationAndBehaviorChanges() {
        StoryCatalog catalog = new StoryCatalog();
        catalog.observe(observation("i1", "type-same", "v1", "impl-a",
                "LANE:main", "A", "B", "C"), "n1");
        catalog.observe(observation("i2", "type-same", "v2", "impl-b",
                "LANE:main", "A", "B", "C"), "n1");
        catalog.observe(observation("i3", "type-old", "v1", "impl-old",
                "LANE:main", "A", "B", "C", "D"), "n1");
        catalog.observe(observation("i4", "type-new", "v2", "impl-new",
                "LANE:main", "A", "B", "X", "D"), "n1");

        StoryDiff diff = new StoryDiffService().compare(catalog, "orders:v1:test", "orders:v2:test");
        assertTrue(diff.isComparable());
        assertTrue(diff.getChanges().stream().anyMatch(change ->
                change.getLineageKind() == LineageKind.IMPLEMENTATION_MOVED && !change.isBehaviorChanged()));
        StoryChange evolved = diff.getChanges().stream()
                .filter(change -> change.getLineageKind() == LineageKind.EVOLVED).findFirst().orElse(null);
        assertNotNull(evolved);
        assertTrue(evolved.isBehaviorChanged());
        assertEquals(3, evolved.getFirstDivergenceIndex());
        assertEquals("C", evolved.getBeforeToken());
        assertEquals("X", evolved.getAfterToken());
    }

    @Test
    void reportsCountFindingAndSourceChangesForSameType() {
        StoryCatalog catalog = new StoryCatalog();
        StoryObservation before = observation("count-1", "type-count", "v1", "impl", "LANE:main", "SQL|SELECT|orders");
        before.getMetrics().put("SQL.count", 1L);
        before.setSourceAnchors(anchors("example.OrderService", "list", 42));
        StoryObservation after = observation("count-2", "type-count", "v2", "impl", "LANE:main", "SQL|SELECT|orders");
        after.getMetrics().put("SQL.count", 20L);
        after.setSourceAnchors(anchors("example.OrderService", "list", 42));
        StoryFinding finding = new StoryFinding();
        finding.setKind(FindingKind.N_PLUS_ONE);
        finding.setKey("N_PLUS_ONE|orders");
        after.getFindings().add(finding);
        catalog.observe(before, "n1");
        catalog.observe(after, "n1");

        StoryChange change = new StoryDiffService().compare(catalog, "orders:v1:test", "orders:v2:test")
                .getChanges().get(0);
        assertTrue(change.isMetricsChanged());
        assertTrue(change.getMetricChanges().stream().anyMatch(metric ->
                "SQL.count".equals(metric.getMetric()) && metric.getBeforeValue() == 1 && metric.getAfterValue() == 20));
        assertTrue(change.getAddedFindings().contains("N_PLUS_ONE|orders"));
        assertEquals("example.OrderService", change.getAfterSourceAnchors().getAnchors().get(0).getClassName());
    }

    private SourceAnchorSet anchors(String className, String method, int line) {
        SourceAnchor anchor = new SourceAnchor();
        anchor.setRole(SourceAnchorRole.BUSINESS_ORIGIN);
        anchor.setClassName(className);
        anchor.setMethodName(method);
        anchor.setLineNumber(line);
        anchor.setConfidence(1.0);
        SourceAnchorSet result = SourceAnchorSet.empty();
        result.add(anchor);
        return result;
    }
    @Test
    void divergenceUsesSelectedBuildSourcesInsteadOfFirstTypeObservation() {
        StoryCatalog catalog = new StoryCatalog();
        StoryObservation before = observation("specific-before", "old", "v1", "impl1", "LANE:main", "A", "B", "C", "D");
        StoryObservation seed = observation("specific-seed", "new", "v0", "impl0", "LANE:main", "A", "B", "X", "D");
        StoryObservation after = observation("specific-after", "new", "v2", "impl2", "LANE:main", "A", "B", "X", "D");
        stepAnchors(before, 42); stepAnchors(seed, 5); stepAnchors(after, 99);
        catalog.observe(seed, "n1"); catalog.observe(before, "n1"); catalog.observe(after, "n1");
        StoryChange change = new StoryDiffService().compare(catalog, "orders:v1:test", "orders:v2:test").getChanges().get(0);
        assertEquals(LineageKind.EVOLVED, change.getLineageKind());
        assertEquals(42, change.getBeforeSourceAnchors().getAnchors().get(0).getLineNumber());
        assertEquals(99, change.getAfterSourceAnchors().getAnchors().get(0).getLineNumber());
    }
    private void stepAnchors(StoryObservation observation, int line) {
        observation.setSourceAnchors(anchors("example.OrderService", "list", line));
        for (int i = 0; i < observation.getCanonicalTokens().size(); i++) {
            StoryStep step = new StoryStep(); step.setStepId("main:" + i); step.setToken(observation.getCanonicalTokens().get(i));
            step.setSourceAnchors(anchors("example.OrderService", "list", line)); observation.getCanonicalSteps().add(step);
        }
    }

    private StoryObservation observation(String instance, String type, String buildVersion,
                                         String implementation, String... tokens) {
        StoryObservation observation = new StoryObservation();
        observation.setStoryInstanceId(instance);
        observation.setFamilyId("family-orders");
        observation.setFamilyKey("orders|HTTP|GET|/orders/{id}|OrderController.get");
        observation.setStoryTypeId(type);
        observation.setPathHash(type);
        observation.setVariantHash(type);
        observation.setImplementationHash(implementation);
        observation.setOutcome("HTTP:2xx");
        observation.setCanonicalTokens(Arrays.asList(tokens));
        observation.setCompleteness(StoryCompleteness.COMPLETE);
        observation.setBaselineEligible(true);
        observation.setObservedAt(System.currentTimeMillis());
        observation.setDurationMs(10);
        BuildIdentity build = new BuildIdentity();
        build.setAppName("orders");
        build.setBuildId("orders:" + buildVersion + ":test");
        observation.setBuildIdentity(build);
        return observation;
    }
}
