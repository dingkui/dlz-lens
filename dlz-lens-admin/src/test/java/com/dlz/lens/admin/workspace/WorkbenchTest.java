package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.model.StoryCompleteness;
import com.dlz.lens.admin.security.ConsoleSettings;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.transport.CaptureHeartbeat;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class WorkbenchTest {
    private AdminEventProcessor processor;
    private Workbench wb;

    @BeforeEach void init() {
        var config = new AdminProcessingConfig();
        config.setMaxTraces(1000);
        processor = new AdminEventProcessor(config);
        processor.start();
        wb = new Workbench(processor, new LensAdminProperties(), null, null);
    }

    @AfterEach void close() {
        wb.close();
        processor.close();
    }

    private RequestTrace sample(int n, String build, String path, int reads) {
        var t = new RequestTrace();
        t.setAppName("orders");
        t.setBuildId(build);
        t.setRequestMethod("GET");
        t.setInstanceId("node");
        t.setRouteTemplate("/orders");
        t.setStoryInstanceId("case-" + n);
        t.setDistributedTraceId("shared");
        t.setCatalogPathId(path);
        t.setStartTime(n * 10000L);
        t.setEndTime(t.getStartTime() + 1800);
        t.setTotalCostMs(1800);
        t.setSqlCount(reads);
        t.setHttpStatus(200);
        t.setCompleted(true);
        t.setEvidenceFinalized(true);
        t.setCompleteness(StoryCompleteness.COMPLETE);
        var events = new ArrayList<SqlRecord>();
        for (int i = 0; i < reads; i++) {
            var r = new SqlRecord();
            r.setId("sql-" + n + "-" + i);
            r.setTimestamp(t.getStartTime() + i);
            r.setStoryInstanceId(t.getStoryInstanceId());
            r.setType(ExecuteType.SELECT);
            r.setOperationType("SELECT");
            r.setDataSourceName("db");
            r.setCostMs(5);
            r.setSql("select id from orders where id = ?");
            r.caseSql = new CaseSql("select id from orders where id = " + (500+i), null);
            events.add(r);
        }
        t.setRecords(events);
        return t;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> rows(Map<String,Object> result, String name) {
        return (List<Map<String,Object>>)result.get(name);
    }

    @Test void filterBeforeLimitAndKeepCountsDistinct() {
        processor.getStorage().restoreTraces(IntStream.rangeClosed(1,510)
                .mapToObj(i -> sample(i,i==1?"rare":"current","path",2)).toList());
        var q = new TraceSearchQuery();
        q.setLimit(500);
        assertEquals(500,rows(wb.search(q),"traces").size());
        assertEquals(510,wb.search(q).get("total"));
        assertNull(Workbench.exact(processor,"shared"));
        var top = rows(wb.aggregates(q,false,"count",1),"digests").get(0);
        assertEquals(1020L,top.get("sqlCount"));
        assertEquals(510,top.get("executionCount"));
        var digest = (String)top.get("digestId");
        assertFalse(WorkbenchStore.encode(top).contains("id = 500"));
        assertEquals(510,wb.issues(q,"SLOW").get("executionCount"));
        q.setFinding("SLOW");
        q.setBuildId("rare");
        assertEquals(1,wb.search(q).get("total"));
        var found = rows(wb.executions(q,digest,true),"executions").get(0);
        assertEquals(2,found.get("matchCount"));
        assertEquals("sql-1-0",found.get("firstEventId"));
        assertTrue(((CaseSql)found.get("statement")).sql().endsWith("500"));
        assertFalse(rows(wb.executions(q,digest,false),"executions").get(0).containsKey("statement"));
        q.setLimit(501);
        assertThrows(IllegalArgumentException.class,()->wb.search(q));
    }

    @Test void equivalentPathsShareNotesAcrossBuildsButDifferentPathsDoNot() {
        RequestTrace one=sample(1,"a","x",2), two=sample(2,"b","x",3), three=sample(3,"b","y",1);
        processor.getStorage().restoreTraces(List.of(one,two,three));
        String id = wb.view(one).story;
        assertFalse(id.isBlank());
        assertEquals(id,wb.view(two).story);
        assertNotEquals(id,wb.view(three).story);
        var path=wb.story(id,null);
        assertEquals(2,path.get("executionCount"));
        assertEquals(1,rows(path,"steps").size());
        assertEquals(wb.view(one).steps.get("sql-1-0"),wb.view(one).steps.get("sql-1-1"));
        var edit=Map.<String,Object>of("target","STORY","action","SAVE","expectedRevision",0,
                "content",Map.of("title","读取订单"),"requestId","first");
        assertEquals(1,wb.notes.edit(id,edit).revision());
        assertEquals(1,wb.notes.edit(id,edit).revision());
        assertEquals("读取订单",wb.story(id,"b").get("title"));
        assertEquals("",wb.story(wb.view(three).story,null).get("title"));
        var q=new HashMap<String,Object>(Map.of("storyId",id,"appName","orders","buildId","a"));
        assertEquals("LOCKED",wb.notes.proposal("get_knowledge_context",q).get("status"));
        q.put("stepId",wb.view(one).steps.get("sql-1-0"));
        var lease=wb.notes.proposal("get_knowledge_context",q);
        q.putAll(Map.of("lease",lease.get("lease"),"expectedRevision",0,"requestId","proposal",
                "title","获取订单","description","读取订单行"));
        assertEquals("PENDING",wb.notes.proposal("update_knowledge",q).get("status"));
        var suggested=wb.notes.get(id,(String)q.get("stepId"));
        assertTrue(suggested.content().isEmpty());
        var approval=Map.<String,Object>of("stepId",q.get("stepId"),"target","STEP","action","ACCEPT",
                "expectedRevision",1,"requestId","second","suggestionId",suggested.suggestionId());
        assertEquals("获取订单",wb.notes.edit(id,approval).content().get("label"));
        assertThrows(ResponseStatusException.class,()->wb.notes.edit(id,Map.of("action","UNLOCK","expectedRevision",0)));
    }

    @Test void protectedCasesInvalidateStaleCleanupAndSurviveEviction() {
        var a=sample(1,"a","x",2);
        var b=sample(2,"b","x",2);
        processor.getStorage().restoreTraces(List.of(a,b));
        var all=new WorkbenchData.Target("orders","STORY",wb.view(a).story,false);
        var plan=wb.data.preview(all);
        wb.data.favorite("case-1",true);
        assertThrows(ResponseStatusException.class,()->wb.data.confirm((String)plan.get("planId"),"id"));
        assertFalse(wb.data.preview(all).get("blockedReason").toString().isEmpty());
        var keep=new WorkbenchData.Target("orders","STORY",wb.view(a).story,true);
        assertEquals(0,wb.data.preview(keep).get("willDelete"));
        processor.getStorage().restoreTraces(List.of(b));
        assertEquals(2,Workbench.exact(processor,"case-1").getRecords().size());
        assertEquals(2,wb.retained().size());
        var single=new WorkbenchData.Target("orders","EXECUTION","case-2",false);
        var remove=wb.data.preview(single);
        var result=wb.data.confirm((String)remove.get("planId"),"delete");
        assertNull(Workbench.exact(processor,"case-2"));
        wb.data.undo((String)result.get("operationId"));
        wb.data.undo((String)result.get("operationId"));
        assertNotNull(Workbench.exact(processor,"case-2"));
        assertThrows(ResponseStatusException.class,()->processor.cleanup("orders",true));
        wb.data.favorite("case-1",false);
        assertNotNull(Workbench.exact(processor,"case-1"));
    }

    @Test void controlChannelDoesNotCrossAppsAndRejectsConcurrentInstances() {
        var policies=new ClientPolicies(null,1200);
        var h=new CaptureHeartbeat();
        h.setAppName("a");h.setInstanceId("local");h.setBootId("one");h.setLevel("LOG");h.setBaseLevel("LOG");
        policies.heartbeat(h);
        String id=(String)policies.clients("a",List.of()).get(0).get("clientId");
        var change=new ClientPolicies.Command(0,"WARN",false,"START_30M");
        var p=policies.change(id,change);
        assertEquals(1,p.revision());
        assertTrue(p.fullUntil()>System.currentTimeMillis());
        assertThrows(ResponseStatusException.class,()->policies.change(id,change));
        assertEquals(1,policies.heartbeat(h).getDesiredRevision());
        h.setAppName("b");
        assertEquals(0,policies.heartbeat(h).getDesiredRevision());
        h.setAppName("a");h.setBootId("two");
        assertEquals(0,policies.heartbeat(h).getDesiredRevision());
        assertEquals("CONFLICT",policies.clients("a",List.of()).get(0).get("state"));
    }

    @Test void passwordAndMcpRequireTheCurrentRevision() {
        var state=new ConsoleSettings();
        state.initialize(null,"test",true);
        state.change("old","old","new-password");
        assertFalse(state.matches("old","old"));
        assertTrue(state.matches("old","new-password"));
        assertEquals(1,state.version());
        assertFalse(state.toggle(false,0).enabled());
        assertThrows(ResponseStatusException.class,()->state.toggle(true,0));
    }
}
