package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.admin.model.*;
import com.dlz.lens.admin.model.RequestTrace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 调查服务测试：验证最近缓冲驱逐后可重开保存证据并展示单次观测变化、拒绝不同显式输入/场景/环境/路由/方法/应用、不完整或未终结证据绝不成为修复结论、后到的现场标签不能改写已保存基线比较条件、拒绝同一实例或未知接口身份且不发布误导性修复增量、对比分离的现场证据且不改变原始采集数据、报告包含有用事实与来源位置但不含秘密/绝对路径/执行 SQL、校验恰好一个 after 及缺失或畸形保存引用。
 */
class InvestigationServiceTest {
    @TempDir Path directory;

    @Test void reopensBeforeEvidenceAfterRecentBufferEvictionAndShowsSingleObservationChanges() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore first = new SavedStoryStore(directory);
            SavedStory before = first.save(trace("before", 6), build(), "before");
            collector.clear();
            SavedStoryStore reopened = new SavedStoryStore(directory);
            SavedStory after = reopened.save(trace("after", 1), build(), "after");
            InvestigationService service = new InvestigationService(collector, reopened);
            Map<String, Object> result = service.compare(request(before, after));
            assertThat(result.get("status")).isEqualTo("OBSERVATION_ONLY");
            assertThat(result.get("canCompare")).isEqualTo(true);
            Map<?, ?> sql = metrics(result).stream().filter(m -> "sqlCount".equals(m.get("key"))).findFirst().get();
            assertThat(sql.get("before")).isEqualTo(6L); assertThat(sql.get("after")).isEqualTo(1L); assertThat(sql.get("delta")).isEqualTo(-5L);
            assertThat(String.valueOf(result.get("findings"))).contains("resolved=[N_PLUS_ONE, REPEATED_QUERY]");
            assertThat(String.valueOf(result.get("notes"))).contains("未确认", "每侧只有一次观察", "业务结果与断言尚未验证");
            assertThat(result).doesNotContainKey("pass");
            assertThat(collector.getStorage().getTrace("before")).isNull();
        } finally { collector.stop(); }
    }

    @Test void rejectsDifferentExplicitInputScenarioEnvironmentRouteMethodAndApplication() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); InvestigationService service = new InvestigationService(collector, store);
            RequestTrace baseline = trace("before", 1); baseline.setInputLabel("small"); baseline.setScenario("list"); baseline.setEnvironmentLabel("test");
            SavedStory before = store.save(baseline, build(), "before");
            for (String key : Arrays.asList("input", "scenario", "environment", "route", "method", "app")) {
                RequestTrace changed = trace("after-" + key, 1); changed.setInputLabel("small"); changed.setScenario("list"); changed.setEnvironmentLabel("test");
                if ("input".equals(key)) changed.setInputLabel("large");
                if ("scenario".equals(key)) changed.setScenario("reserve");
                if ("environment".equals(key)) changed.setEnvironmentLabel("prod");
                if ("route".equals(key)) changed.setRouteTemplate("/customers/{id}");
                if ("method".equals(key)) changed.setRequestMethod("POST");
                if ("app".equals(key)) changed.setAppName("other");
                Map<String, Object> result = service.compare(request(before, store.save(changed, build(), "after")));
                assertThat(result.get("status")).as(key).isEqualTo("NOT_COMPARABLE");
                assertThat(result.get("canCompare")).as(key).isEqualTo(false);
                assertThat(String.valueOf(result.get("notes"))).contains("不能把差异归因");
            }
        } finally { collector.stop(); }
    }

    @Test void incompleteOrUnfinalizedEvidenceCanNeverBecomeARepairConclusion() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); InvestigationService service = new InvestigationService(collector, store);
            SavedStory before = store.save(trace("before", 1), build(), "before");
            for (String state : Arrays.asList("partial", "unfinalized", "open", "timeout")) {
                RequestTrace incomplete = trace(state, 1);
                if ("partial".equals(state)) incomplete.markDroppedEvent();
                if ("unfinalized".equals(state)) incomplete.setEvidenceFinalized(false);
                if ("open".equals(state)) incomplete.setCompleted(false);
                if ("timeout".equals(state)) incomplete.markTimedOut();
                Map<String, Object> result = service.compare(request(before, store.save(incomplete, build(), "incomplete")));
                assertThat(result.get("status")).as(state).isEqualTo("INCOMPLETE");
                assertThat(result.get("canCompare")).as(state).isEqualTo(false);
            }
        } finally { collector.stop(); }
    }

    @Test void laterLiveScenarioLabelsCannotRewriteSavedBaselineComparisonConditions() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); String id = UUID.randomUUID().toString();
            RequestTrace original = trace(id, 1); original.setInputLabel("small"); original.setScenario("list"); original.setEnvironmentLabel("test");
            SavedStory before = store.save(original, build(), "before");
            original.setInputLabel("large");
            RequestTrace changed = trace("after", 1); changed.setInputLabel("large"); changed.setScenario("list"); changed.setEnvironmentLabel("test");
            SavedStory after = store.save(changed, build(), "after");
            Map<String, Object> result = new InvestigationService(collector, store).compare(request(before, after));
            assertThat(result.get("status")).isEqualTo("NOT_COMPARABLE");
            assertThat(((Map<?, ?>) result.get("before")).get("inputLabel")).isEqualTo("small");
            assertThat(store.read(before.getSavedId()).getInstance().getInputLabel()).isEqualTo("small");
        } finally { collector.stop(); }
    }

    @Test void refusesOneInstanceOrUnknownInterfaceIdentityAndDoesNotPublishMisleadingRepairDeltas() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); InvestigationService service = new InvestigationService(collector, store);
            SavedStory before = store.save(trace("before", 6), build(), "before");
            assertThat(service.compare(request(before, before)).get("status")).isEqualTo("NOT_COMPARABLE");
            for (String unknown : Arrays.asList("method", "route")) {
                RequestTrace trace = trace("after-" + unknown, 1);
                if ("method".equals(unknown)) trace.setRequestMethod("UNKNOWN");
                else { trace.setRouteTemplate(null); trace.setRequestUrl(null); }
                Map<String, Object> result = service.compare(request(before, store.save(trace, build(), "after")));
                assertThat(result.get("status")).as(unknown).isEqualTo("NOT_COMPARABLE");
                assertThat(result.get("canCompare")).isEqualTo(false);
            }
            RequestTrace incomplete = trace("incomplete", 1); incomplete.markDroppedEvent();
            SavedStory savedIncomplete = store.save(incomplete, build(), "incomplete");
            String report = new InvestigationReportService(service).report(before.getSavedId(), savedIncomplete.getSavedId());
            assertThat(report).contains("INCOMPLETE", "不计算修改结论", "修改后诊断事实");
            assertThat(report).doesNotContain("变化（后减前）", "本次未再次观察到：", "首次路线分歧位于");
        } finally { collector.stop(); }
    }

    @Test void comparesDetachedLiveEvidenceWithoutSavingOrMutatingRawCollectorData() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); SavedStory before = store.save(trace("before", 1), build(), "before");
            SqlRecord raw = new SqlRecord(); raw.setType(ExecuteType.SELECT); raw.setOperationType("SELECT"); raw.setSql("select secret from products where token='raw-private'");
            raw.setStoryInstanceId("live"); raw.setTraceId("live"); collector.getStorage().record(raw);
            collector.getStorage().completeTrace("live", "/orders/92?password=private", "GET", 10, 20, 10, 200, null, null);
            RequestTrace live = collector.getStorage().getTrace("live"); live.setAppName("demo"); live.setRouteTemplate("/orders/{orderId}"); live.setEvidenceFinalized(true);
            Map<String, String> request = new HashMap<>(); request.put("beforeSavedId", before.getSavedId()); request.put("afterStoryInstanceId", "live");
            Map<String, Object> result = new InvestigationService(collector, store).compare(request);
            assertThat(result.get("status")).isEqualTo("OBSERVATION_ONLY");
            assertThat(String.valueOf(result)).doesNotContain("raw-private", "password=private", "select secret");
            assertThat(raw.getSql()).contains("raw-private"); assertThat(store.list()).hasSize(1);
            assertThat(result.get("firstDivergence")).isNotNull();
        } finally { collector.stop(); }
    }

    @Test void reportContainsUsefulFactsAndSourceLocationsWithoutSecretsPathsOrExecutionSql() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(directory); RequestTrace trace = trace("incident", 6);
            trace.setRequestUrl("/orders/42?token=request-secret");
            SourceAnchor source = new SourceAnchor(); source.setRole(SourceAnchorRole.BUSINESS_ORIGIN);
            source.setClassName("demo.OrderService"); source.setMethodName("list"); source.setFileName("OrderService.java");
            source.setFilePath("D:\\private\\customer\\OrderService.java"); source.setRepoRelativePath("/home/alice/project/OrderService.java");
            source.setLineNumber(38); source.setConfidence(0.9);
            for (SqlRecord record : trace.getRecords()) {
                record.setSql("select id from orders where customer='sql-secret'");
                record.setErrorMessage("authorization=error-secret"); record.setSourceAnchors(SourceAnchorSet.empty()); record.getSourceAnchors().add(source);
            }
            SavedStory saved = store.save(trace, build(), "issue password=title-secret D:\\private\\customer\\log.txt /home/alice/report.log");
            SavedStory after = store.save(trace("after", 1), build(), "after");
            String report = new InvestigationReportService(new InvestigationService(collector, new SavedStoryStore(directory)))
                    .report(saved.getSavedId(), after.getSavedId());
            assertThat(report).contains("GET /orders/{var}", "N_PLUS_ONE", "OrderService.java:38", "demo.OrderService.list", "OBSERVATION_ONLY", "未验证业务断言");
            assertThat(report).doesNotContain("sql-secret", "param-secret", "request-secret", "error-secret", "title-secret", "D:\\private", "/home/alice", "select id from orders");
            assertThat(trace.getRecords().get(0).getSql()).contains("sql-secret");
        } finally { collector.stop(); }
    }

    @Test void validatesExactlyOneAfterAndMissingOrMalformedSavedReferences() throws Exception {
        AdminEventProcessor collector = collector();
        try {
            SavedStoryStore store = new SavedStoryStore(); InvestigationService service = new InvestigationService(collector, store);
            SavedStory before = store.save(trace("before", 1), build(), "before");
            Map<String, String> request = new HashMap<>(); request.put("beforeSavedId", before.getSavedId());
            assertThrows(IllegalArgumentException.class, () -> service.compare(request));
            request.put("afterSavedId", UUID.randomUUID().toString()); request.put("afterStoryInstanceId", "live");
            assertThrows(IllegalArgumentException.class, () -> service.compare(request));
            request.remove("afterStoryInstanceId"); assertThrows(InvestigationService.EvidenceNotFoundException.class, () -> service.compare(request));
            request.put("beforeSavedId", "../../private/credentials"); assertThrows(IllegalArgumentException.class, () -> service.compare(request));
        } finally { collector.stop(); }
    }

    private AdminEventProcessor collector() { return new AdminEventProcessor(new AdminProcessingConfig()); }
    private Map<String, String> request(SavedStory before, SavedStory after) {
        Map<String, String> result = new HashMap<>(); result.put("beforeSavedId", before.getSavedId()); result.put("afterSavedId", after.getSavedId()); return result;
    }
    @SuppressWarnings("unchecked") private List<Map<String, Object>> metrics(Map<String, Object> result) { return (List<Map<String, Object>>) result.get("metrics"); }
    private BuildIdentity build() { BuildIdentity build = new BuildIdentity(); build.setAppName("demo"); build.setBuildId("demo:v1:test"); build.setVersion("v1"); return build; }
    private RequestTrace trace(String id, int count) {
        RequestTrace trace = new RequestTrace(id); trace.setAppName("demo"); trace.setBuildId("demo:v1:test"); trace.setBuildVersion("v1");
        trace.setRequestMethod("GET"); trace.setRequestUrl("/orders/42"); trace.setRouteTemplate("/orders/{orderId}"); trace.setStartTime(1000);
        for (int i = 0; i < count; i++) { SqlRecord record = new SqlRecord(); record.setType(ExecuteType.SELECT); record.setOperationType("SELECT");
            record.setSql("select id from orders where id = " + (i + 1)); record.setCostMs(2); trace.addRecord(record); }
        trace.complete(1020, 20, 200, null, null); trace.setEvidenceFinalized(true); return trace;
    }
}
