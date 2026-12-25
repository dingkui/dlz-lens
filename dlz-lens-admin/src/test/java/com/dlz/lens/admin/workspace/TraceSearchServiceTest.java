package com.dlz.lens.admin.workspace;
import com.dlz.lens.admin.storage.InMemoryStorage;
import com.dlz.lens.admin.model.RequestTrace;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
/**
 * 请求检索服务测试：验证客户端选择在分页前生效、所有留存请求先过滤再分页并结合证据与版本、任务过滤不混入 HTTP 或尝试记录、区分业务失败与 HTTP 失败及已恢复错误、拒绝模糊过滤而不是返回未过滤结果。
 */
class TraceSearchServiceTest {
    @Test void clientSelectionIsAppliedBeforePaging() {
        var store = new InMemoryStorage(10,10);
        for (String node : List.of("node-a","node-b")) {
            store.completeTrace(node,"/orders","GET",100,200,100,200,null,null);
            var t=store.getTrace(node);
            t.setAppName("orders"); t.setBuildId("v1"); t.setInstanceId(node); t.setObservedTypeId("story-"+node);
        }
        var q = new TraceSearchQuery();
        q.setAppName("orders"); q.setBuildId("v1"); q.setInstanceId("node-a"); q.setLimit(1);
        var search = new TraceSearchService(store);
        assertEquals(1,search.search(q).get("total"));
        q.setStoryTypeId("story-node-b");
        assertEquals(0,search.search(q).get("total"));
        q.setStoryTypeId("story-node-a");
        assertEquals(1,search.search(q).get("total"));
        q.setBuildId("v2");
        assertEquals(0,search.search(q).get("total"));
    }

    @Test void filtersAllRetainedRequestsBeforePagingAndCombinesEvidenceAndVersion() {
        InMemoryStorage storage = new InMemoryStorage(100, 100);
        storage.completeTrace("old-failure", "/orders/42", "GET", 100, 200, 100, 500, "Error", "database unavailable");
        RequestTrace old = storage.getTrace("old-failure"); old.setBuildId("orders:v1:test"); old.setAppName("orders");
        storage.completeTrace("recent-success", "/health", "GET", 300, 301, 1, 200, null, null);
        TraceSearchQuery query = new TraceSearchQuery(); query.setLimit(1); query.setFinding("ERROR");
        query.setEndpoint("/orders"); query.setStatus("5xx"); query.setMinDurationMs(50L); query.setBuildId("orders:v1:test");
        Map<String, Object> result = new TraceSearchService(storage).search(query);
        assertEquals(1, result.get("total")); assertEquals(2, result.get("retainedCount"));
        Map<?, ?> summary = ((List<Map<?, ?>>) result.get("traces")).get(0);
        assertEquals("old-failure", summary.get("storyInstanceId"));
        assertFalse(summary.containsKey("records"), "list responses must not repeat large event graphs");
        query.setOffset(1); result = new TraceSearchService(storage).search(query);
        assertEquals(1, result.get("total")); assertTrue(((List<?>) result.get("traces")).isEmpty());
        query.setOffset(0); query.setBuildId("orders:v2:test"); assertEquals(0, new TraceSearchService(storage).search(query).get("total"));
    }
    @Test void filtersTasksWithoutMixingHttpOrAttempts() {
        InMemoryStorage storage = new InMemoryStorage(10, 10);
        storage.completeTrace("http", "/task/scan", "POST", 1, 3, 2, 200, null, null);
        storage.completeTrace("task", null, null, 2, 4, 2, 0, "IllegalStateException", "boom");
        storage.getTrace("task").setTriggerType(com.dlz.lens.protocol.model.TriggerType.QUEUE);
        storage.getTrace("task").setRouteTemplate("/task/scan");
        TraceSearchService service = new TraceSearchService(storage);
        TraceSearchQuery query = new TraceSearchQuery();
        query.setKeyword("scan");
        assertEquals(2, service.search(query).get("total"));
        query.setTriggerType("QUEUE");
        query.setFinding("FAILED");
        assertEquals(1, service.search(query).get("total"));
        assertFalse(TraceSearchService.summary(storage.getTrace("task")).containsKey("httpStatus"));
        query.setStatus("2xx");
        assertEquals(0, service.search(query).get("total"));
        query.setTriggerType("HTTP");
        query.setFinding(null);
        assertEquals(1, service.search(query).get("total"));
    }

    @Test void separatesBusinessFailuresFromHttpFailuresAndRecoveredErrors() {
        InMemoryStorage storage = new InMemoryStorage(10, 10);
        storage.completeTrace("domain", "/pay", "POST", 1, 3, 2, 200, "BusinessFailure", "code=400");
        storage.completeTrace("http", "/pay", "POST", 2, 3, 1, 401, null, null);
        storage.completeTrace("recovered", "/pay", "POST", 3, 4, 1, 200, null, null);
        storage.getTrace("recovered").setHasError(true);
        TraceSearchService service = new TraceSearchService(storage);
        TraceSearchQuery query = new TraceSearchQuery();
        query.setFinding("FAILED");
        assertEquals(2, service.search(query).get("total"));
        query.setFinding("BUSINESS_FAILURE");
        assertEquals(1, service.search(query).get("total"));
        query.setFinding("ERROR");
        assertEquals(3, service.search(query).get("total"));
        query.setKeyword("businessfailure");
        assertEquals(1, service.search(query).get("total"));
        storage.getTrace("domain").setAppName("orders");
        query.setAppName("payments");
        Map<String, Object> result = service.search(query);
        assertEquals(0, result.get("total"));
        assertEquals(List.of("orders"), result.get("applications"));
    }

    @Test void rejectsAmbiguousFiltersRatherThanReturningUnfilteredResults() {
        TraceSearchService service = new TraceSearchService(new InMemoryStorage(10, 10));
        TraceSearchQuery q = new TraceSearchQuery(); q.setStatus("failed");
        assertThrows(IllegalArgumentException.class, () -> service.search(q));
        q.setStatus(null); q.setOffset(-1); assertThrows(IllegalArgumentException.class, () -> service.search(q));
        q.setOffset(0); q.setMinDurationMs(100L); q.setMaxDurationMs(10L);
        assertThrows(IllegalArgumentException.class, () -> service.search(q));
    }
}
