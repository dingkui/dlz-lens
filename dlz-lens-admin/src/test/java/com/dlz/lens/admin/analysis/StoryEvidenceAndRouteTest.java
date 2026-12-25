package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.*;
import com.dlz.lens.admin.model.*;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.transport.TraceCompletion;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 故事证据与路由测试：验证 N+1 指向精确重复事件并给出耗时贡献、事务风险包含观测边界与精确 HTTP 事件、Redis 重复读要求相同指纹且不改变规范身份、场景标签只是事实不进入身份、业务路由文档输出表/服务/因果步骤与构建特定来源。
 */
class StoryEvidenceAndRouteTest {
    @Test void nPlusOnePointsToExactRepeatedEventsWithCostContribution() {
        RequestTrace trace = trace("queries");
        for (int i = 0; i < 4; i++) trace.addRecord(record("q" + i, ExecuteType.SELECT, "SELECT", "select * from orders where id=" + i, 20, null));
        trace.addRecord(record("other", ExecuteType.HTTP, "GET", "GET https://inventory/items/42", 20, null));
        trace.complete(2000, 100, 200, null, null);
        StoryObservation observation = new StoryCompiler(4).compile(trace, build("before"));
        StoryFinding finding = observation.getFindings().stream().filter(item -> item.getKind() == FindingKind.N_PLUS_ONE).findFirst().orElseThrow(AssertionError::new);
        assertEquals(4, finding.getOccurrenceCount()); assertEquals(4, finding.getEvidence().size()); assertEquals("q0", finding.getEvidence().get(0).getEventId());
        assertEquals("OrderService", finding.getEvidence().get(0).getCaller().getSimpleClassName()); assertEquals(80, finding.getTotalDurationMs()); assertEquals(.8, finding.getDurationContributionRatio(), .0001);
    }
    @Test void transactionRiskContainsObservedBoundaryAndExactHttpEvent() {
        RequestTrace trace = trace("tx");
        trace.addRecord(record("begin", ExecuteType.TX, "BEGIN", "BEGIN", 0, "tx-one"));
        SqlRecord http = record("http", ExecuteType.HTTP, "GET", "GET https://service/status", 40, "tx-one"); http.addTag("TX_HTTP_RISK"); trace.addRecord(http);
        trace.addRecord(record("commit", ExecuteType.TX, "COMMIT", "COMMIT", 1, "tx-one")); trace.complete(2000, 100, 200, null, null);
        StoryFinding finding = new StoryCompiler().compile(trace, build("before")).getFindings().stream().filter(item -> item.getKind() == FindingKind.TRANSACTION_RISK).findFirst().orElseThrow(AssertionError::new);
        assertEquals("http", finding.getEvidence().get(0).getEventId()); assertEquals(1, finding.getTransactionScopes().size());
        assertTrue(finding.getTransactionScopes().get(0).isBeginObserved()); assertTrue(finding.getTransactionScopes().get(0).isCompletionObserved()); assertEquals(Arrays.asList("begin", "http", "commit"), finding.getTransactionScopes().get(0).getEventIds());
    }
    @Test void redisRepeatedReadsRequireSameFingerprintAndNeverChangeCanonicalIdentity() {
        RequestTrace trace = trace("redis");
        for (int i = 0; i < 4; i++) { SqlRecord record = record("r" + i, ExecuteType.REDIS, "GET", "GET", 5, null); record.setRedisKeyFingerprint(String.format("%064x", 1)); trace.addRecord(record); }
        trace.complete(2000, 20, 200, null, null);
        StoryObservation first = new StoryCompiler(4).compile(trace, build("before"));
        assertTrue(first.getFindings().stream().anyMatch(item -> item.getKind() == FindingKind.REDIS_REPEATED_READ && item.getOccurrenceCount() == 4));
        for (int i = 0; i < trace.getRecords().size(); i++) trace.getRecords().get(i).setRedisKeyFingerprint(String.format("%064x", i + 10));
        StoryObservation distinct = new StoryCompiler(4).compile(trace, build("before"));
        assertFalse(distinct.getFindings().stream().anyMatch(item -> item.getKind() == FindingKind.REDIS_REPEATED_READ)); assertEquals(first.getStoryTypeId(), distinct.getStoryTypeId());
    }
    @Test void scenarioLabelsAreFactsAndStayOutOfStoryIdentity() {
        RequestTrace trace=trace("labeled");trace.setScenario("list-small");trace.setInputLabel("fixture-10");trace.setEnvironmentLabel("ci");
        trace.complete(2000,10,200,null,null);StoryCompiler compiler=new StoryCompiler();
        StoryObservation labeled=compiler.compile(trace,build("before"));
        trace.setScenario(null);trace.setInputLabel(null);trace.setEnvironmentLabel(null);
        StoryObservation untagged=compiler.compile(trace,build("before"));
        assertEquals("list-small",labeled.getScenario());assertEquals("fixture-10",labeled.getInputLabel());
        assertEquals(labeled.getStoryTypeId(),untagged.getStoryTypeId());
        assertThrows(IllegalArgumentException.class,()->ObservationLabels.validate("password=secret"));
    }
    @Test void documentsTablesServicesCausalStepsAndBuildSpecificSource() {
        RequestTrace before = trace("route-before"); before.addRecord(record("sql1", ExecuteType.SELECT, "SELECT", "select * from orders join order_items on orders.id=order_items.order_id", 3, null)); before.addRecord(record("http1", ExecuteType.HTTP, "GET", "GET https://inventory/items/42?token=private", 5, null)); before.complete(2000, 10, 200, null, null);
        StoryCompiler compiler = new StoryCompiler(); StoryCatalog catalog = new StoryCatalog(); catalog.observe(compiler.compile(before, build("before")), compiler.normalizerVersion());
        RequestTrace after = trace("route-after"); SqlRecord moved = record("sql2", ExecuteType.SELECT, "SELECT", "select * from orders join order_items on orders.id=order_items.order_id", 3, null);
        moved.getSourceAnchors().getAnchors().get(0).setLineNumber(99); after.addRecord(moved); after.addRecord(record("http2", ExecuteType.HTTP, "GET", "GET https://inventory/items/77?token=other", 5, null)); after.complete(2000, 10, 200, null, null); catalog.observe(compiler.compile(after, build("after")), compiler.normalizerVersion());
        BusinessRouteService service = new BusinessRouteService(); BusinessRouteReport report = service.describe(catalog, null, "after");
        assertEquals(1, report.getFamilies().size()); BusinessRouteReport.RouteStep sql = report.getFamilies().get(0).getRoutes().get(0).getSteps().stream().filter(step -> "SQL".equals(step.getKind())).findFirst().orElseThrow(AssertionError::new);
        assertTrue(sql.getTables().contains("orders")); assertTrue(sql.getTables().contains("order_items")); assertEquals(99, sql.getSourceAnchors().getAnchors().get(0).getLineNumber());
        String markdown = service.toMarkdown(report); assertTrue(markdown.contains("OrderService.java:99")); assertTrue(markdown.contains("inventory/items/{id}")); assertFalse(markdown.contains("private"));
        assertTrue(service.describe(catalog, null, "missing-build").getFamilies().isEmpty());
    }
    private RequestTrace trace(String id) { RequestTrace trace = new RequestTrace(id); trace.setRequestMethod("GET"); trace.setRequestUrl("/orders"); trace.setRouteTemplate("/orders"); return trace; }
    private BuildIdentity build(String id) { BuildIdentity build = new BuildIdentity(); build.setBuildId(id); build.setAppName("orders"); build.setEnvironment("ci"); return build; }
    private SqlRecord record(String id, ExecuteType type, String operation, String sql, long duration, String transaction) {
        SqlRecord record = new SqlRecord(); record.setId(id); record.setType(type); record.setOperationType(operation); record.setSql(sql); record.setCostMs(duration); record.setTimestamp(1000); record.setLaneId("main"); record.setTransactionId(transaction);
        record.setCaller(new CallerInfo("example.OrderService", "list", "OrderService.java", 42));
        SourceAnchor anchor = new SourceAnchor(); anchor.setClassName("example.OrderService"); anchor.setMethodName("list"); anchor.setFileName("OrderService.java"); anchor.setRepoRelativePath("src/main/java/example/OrderService.java"); anchor.setLineNumber(42); anchor.setRole(SourceAnchorRole.BUSINESS_ORIGIN); anchor.setConfidence(1);
        SourceAnchorSet sources = SourceAnchorSet.empty(); sources.add(anchor); record.setSourceAnchors(sources); return record;
    }
}
