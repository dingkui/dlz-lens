package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.model.RequestTrace;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Story 编译器测试：验证动态值与异步调度不影响 Story Type、构建版本只增修订不改类型身份、不完整故事不成为基线、异步分叉位置参与因果身份、N+1 阈值可配且日志参数不进入身份、跨中间步骤统计同一查询、列表过滤组合成为查询变体而非新 Story Type、不同 JOIN 仍是不同类型、路由变量名不拆分 Family、重复多步骤循环不拆分类型、被捕获事件失败仍改变故事类型。
 */
class StoryCompilerTest {

    @Test
    void valuesAndAsyncLaneSchedulingDoNotChangeStoryType() {
        StoryCompiler compiler = new StoryCompiler();
        StoryObservation left = compiler.compile(trace("one", 42, Arrays.asList("GET https://orders/42", "GET https://stock/99")), build("v1"));
        StoryObservation right = compiler.compile(trace("two", 77, Arrays.asList("GET https://stock/100", "GET https://orders/77")), build("v2"));
        assertTrue(left.isBaselineEligible());
        assertEquals(left.getPathHash(), right.getPathHash());
        assertEquals(left.getStoryTypeId(), right.getStoryTypeId());
    }

    @Test
    void buildVersionCreatesRevisionNotTypeIdentity() {
        StoryCompiler compiler = new StoryCompiler();
        StoryObservation v1 = compiler.compile(trace("v1-instance", 1, null), build("v1"));
        StoryObservation v2 = compiler.compile(trace("v2-instance", 2, null), build("v2"));
        assertEquals(v1.getStoryTypeId(), v2.getStoryTypeId());

        StoryCatalog catalog = new StoryCatalog();
        assertTrue(catalog.observe(v1, compiler.normalizerVersion()));
        assertTrue(catalog.observe(v2, compiler.normalizerVersion()));
        assertEquals(1, catalog.getTypes().size());
        assertEquals(2, catalog.getRevisions().size());
    }

    @Test
    void partialStoryNeverBecomesBaseline() {
        RequestTrace trace = trace("partial", 1, null);
        trace.markDroppedEvent();
        StoryCompiler compiler = new StoryCompiler();
        StoryObservation observation = compiler.compile(trace, build("v1"));
        assertFalse(observation.isBaselineEligible());
        StoryCatalog catalog = new StoryCatalog();
        assertFalse(catalog.observe(observation, compiler.normalizerVersion()));
        assertTrue(catalog.getTypes().isEmpty());
    }

    @Test
    void asyncForkPositionParticipatesInCausalIdentity() {
        StoryCompiler compiler = new StoryCompiler();
        RequestTrace afterFirst = forkTrace("fork-a", false);
        RequestTrace afterSecond = forkTrace("fork-b", true);
        StoryObservation left = compiler.compile(afterFirst, build("v1"));
        StoryObservation right = compiler.compile(afterSecond, build("v1"));
        assertNotEquals(left.getPathHash(), right.getPathHash());
        assertTrue(left.getCanonicalTokens().stream().anyMatch(token -> token.startsWith("ASYNC_FORK|parent=")));
        assertTrue(left.getCanonicalTokens().contains("ASYNC_JOIN|story-finalization"));
    }

    @Test
    void nPlusOneThresholdIsConfigurableAndLogArgumentsStayOutOfIdentity() {
        StoryCompiler compiler = new StoryCompiler(3);
        RequestTrace trace = trace("threshold", 1, null);
        trace.addRecord(sql("threshold", "main", "select * from item where id = 2", 2));
        trace.addRecord(sql("threshold", "main", "select * from item where id = 3", 3));
        trace.addRecord(sql("threshold", "main", "select * from item where id = 4", 4));
        SqlRecord log = new SqlRecord();
        log.setStoryInstanceId("threshold"); log.setLaneId("main"); log.setSeqInTrace(5);
        log.setType(ExecuteType.LOG); log.setOperationType("WARN"); log.setSql("order {} failed for {}");
        trace.addRecord(log);
        trace.complete(System.currentTimeMillis(), 12, 200, null, null);

        StoryObservation observation = compiler.compile(trace, build("v1"));
        assertTrue(observation.getFindings().stream().anyMatch(f -> f.getKind() == FindingKind.N_PLUS_ONE));
        assertTrue(observation.getCanonicalTokens().contains("LOG|WARN|order ? failed for ?"));
    }

    @Test
    void nPlusOneCountsSameQueryAcrossInterveningSteps() {
        StoryCompiler compiler = new StoryCompiler(3);
        RequestTrace trace = trace("intervening", 1, null);
        trace.addRecord(http("intervening", "main", "GET https://inventory/check/1", 2));
        trace.addRecord(sql("intervening", "main", "select * from orders where id = 2", 3));
        trace.addRecord(http("intervening", "main", "GET https://payment/check/1", 4));
        trace.addRecord(sql("intervening", "main", "select * from orders where id = 3", 5));
        trace.complete(System.currentTimeMillis(), 12, 200, null, null);
        StoryObservation observation = compiler.compile(trace, build("v1"));
        assertTrue(observation.getFindings().stream().anyMatch(f ->
                f.getKind() == FindingKind.N_PLUS_ONE && f.getOccurrenceCount() == 3),
                () -> "tokens=" + observation.getCanonicalTokens() + ", counts="
                        + observation.getCanonicalSteps().stream().map(s -> s.getToken() + "=" + s.getOccurrenceCount())
                        .collect(java.util.stream.Collectors.toList()) + ", findings="
                        + observation.getFindings().stream().map(f -> f.getKind() + "=" + f.getOccurrenceCount())
                        .collect(java.util.stream.Collectors.toList()));
    }

    @Test
    void listFilterCombinationsBecomeQueryVariantsNotStoryTypes() {
        StoryCompiler compiler = new StoryCompiler();
        RequestTrace plain = queryTrace("plain", "select id, status from orders");
        RequestTrace filtered = queryTrace("filtered", "select id, status from orders where status = 'PAID' "
                + "and user_id = 42 order by create_time desc limit 20");
        StoryObservation left = compiler.compile(plain, build("v1"));
        StoryObservation right = compiler.compile(filtered, build("v1"));
        assertEquals(left.getStoryTypeId(), right.getStoryTypeId());
        assertNotEquals(left.getQueryVariantSignatures().values().iterator().next(),
                right.getQueryVariantSignatures().values().iterator().next());

        StoryCatalog catalog = new StoryCatalog();
        assertTrue(catalog.observe(left, compiler.normalizerVersion()));
        assertTrue(catalog.observe(right, compiler.normalizerVersion()));
        assertEquals(1, catalog.getTypes().size());
        assertEquals(2, catalog.getRevisions().get(0).getQueryVariantCounts().size());
    }

    @Test
    void differentJoinsStillCreateDifferentStoryTypes() {
        StoryCompiler compiler = new StoryCompiler();
        StoryObservation plain = compiler.compile(queryTrace("plain-join", "select o.id from orders o where o.id = 1"), build("v1"));
        StoryObservation secured = compiler.compile(queryTrace("secured-join", "select o.id from orders o "
                + "join user_permission p on p.user_id = o.user_id where o.id = 1"), build("v1"));
        assertNotEquals(plain.getStoryTypeId(), secured.getStoryTypeId());
    }

    @Test
    void routeVariableNamesDoNotSplitStoryFamily() {
        StoryCompiler compiler = new StoryCompiler();
        RequestTrace left = queryTrace("route-id", "select * from orders where id = 1");
        RequestTrace right = queryTrace("route-order-id", "select * from orders where id = 2");
        left.setRouteTemplate("/orders/{id}");
        right.setRouteTemplate("/orders/{orderId}");
        assertEquals(compiler.compile(left, build("v1")).getFamilyId(),
                compiler.compile(right, build("v1")).getFamilyId());
    }

    @Test
    void repeatedMultiStepLoopDoesNotSplitStoryType() {
        StoryCompiler compiler = new StoryCompiler();
        RequestTrace once = queryTrace("loop-once", "select * from orders where id = 1");
        once.addRecord(http("loop-once", "main", "GET https://inventory/items/1", 2));
        once.complete(System.currentTimeMillis(), 10, 200, null, null);

        RequestTrace repeated = queryTrace("loop-repeat", "select * from orders where id = 2");
        repeated.addRecord(http("loop-repeat", "main", "GET https://inventory/items/2", 2));
        repeated.addRecord(sql("loop-repeat", "main", "select * from orders where id = 3", 3));
        repeated.addRecord(http("loop-repeat", "main", "GET https://inventory/items/3", 4));
        repeated.complete(System.currentTimeMillis(), 12, 200, null, null);
        assertEquals(compiler.compile(once, build("v1")).getStoryTypeId(),
                compiler.compile(repeated, build("v1")).getStoryTypeId());
    }

    @Test
    void caughtEventFailureStillChangesStoryType() {
        StoryCompiler compiler = new StoryCompiler();
        RequestTrace success = queryTrace("event-ok", "select * from orders where id = 1");
        RequestTrace failure = queryTrace("event-error", "select * from orders where id = 2");
        failure.getRecords().get(0).setSuccess(false);
        failure.getRecords().get(0).setErrorType("java.sql.SQLTimeoutException");
        assertNotEquals(compiler.compile(success, build("v1")).getStoryTypeId(),
                compiler.compile(failure, build("v1")).getStoryTypeId());
    }

    private RequestTrace queryTrace(String id, String query) {
        RequestTrace trace = new RequestTrace(id);
        trace.setStoryInstanceId(id);
        trace.setRequestMethod("GET");
        trace.setRouteTemplate("/orders");
        trace.setEntryClassName("example.OrderController");
        trace.setEntryMethodName("list");
        trace.addRecord(sql(id, "main", query, 1));
        trace.complete(System.currentTimeMillis(), 8, 200, null, null);
        return trace;
    }

    private RequestTrace forkTrace(String id, boolean afterSecond) {
        RequestTrace trace = new RequestTrace(id);
        trace.setStoryInstanceId(id);
        trace.setRequestMethod("GET");
        trace.setRouteTemplate("/fork");
        trace.setEntryClassName("example.ForkController");
        trace.setEntryMethodName("run");
        SqlRecord first = sql(id, "main", "select * from first_table", 1);
        SqlRecord second = sql(id, "main", "select * from second_table", 2);
        second.setParentEventId(first.getId());
        SqlRecord child = http(id, "async-worker", "GET https://inventory/items/1", 3);
        child.setParentEventId(afterSecond ? second.getId() : first.getId());
        trace.addRecord(first);
        trace.addRecord(second);
        trace.addRecord(child);
        trace.complete(System.currentTimeMillis(), 10, 200, null, null);
        return trace;
    }

    private RequestTrace trace(String id, int value, java.util.List<String> asyncUrls) {
        RequestTrace trace = new RequestTrace(id);
        trace.setStoryInstanceId(id);
        trace.setDistributedTraceId("distributed");
        trace.setRequestMethod("GET");
        trace.setRequestUrl("/orders/" + value + "?debug=true");
        trace.setRouteTemplate("/orders/{id}");
        trace.setEntryClassName("example.OrderController");
        trace.setEntryMethodName("get");
        trace.addRecord(sql(id, "main", "select * from orders where id = " + value, 1));
        if (asyncUrls != null) {
            int seq = 2;
            for (String url : asyncUrls) trace.addRecord(http(id, "async-" + seq, url, seq++));
        }
        trace.complete(System.currentTimeMillis(), 12, 200, null, null);
        return trace;
    }

    private SqlRecord sql(String story, String lane, String sql, int seq) {
        SqlRecord record = new SqlRecord();
        record.setStoryInstanceId(story);
        record.setLaneId(lane);
        record.setSeqInTrace(seq);
        record.setType(ExecuteType.SELECT);
        record.setOperationType("SELECT");
        record.setSql(sql);
        return record;
    }

    private SqlRecord http(String story, String lane, String url, int seq) {
        SqlRecord record = new SqlRecord();
        record.setStoryInstanceId(story);
        record.setLaneId(lane);
        record.setSeqInTrace(seq);
        record.setType(ExecuteType.HTTP);
        record.setOperationType("HTTP");
        record.setSql(url);
        return record;
    }

    private BuildIdentity build(String version) {
        BuildIdentity build = new BuildIdentity();
        build.setAppName("orders");
        build.setVersion(version);
        build.setBuildId("orders:" + version + ":test");
        return build;
    }
}
