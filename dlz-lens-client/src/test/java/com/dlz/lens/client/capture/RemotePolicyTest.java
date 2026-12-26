package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.transport.CaptureHeartbeat;
import com.dlz.lens.protocol.transport.TraceCompletion;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemotePolicyTest {
    private static CaptureHeartbeat.Reply policy(long rev,String level,boolean push) {
        CaptureHeartbeat.Reply r=new CaptureHeartbeat.Reply();
        r.setDesiredRevision(rev);r.setLevel(level);r.setPushParameters(push);r.setSlowRequestMs(1000);
        return r;
    }
    private static EventRecord sql(String id) {
        EventRecord event=new EventRecord();
        event.setStoryInstanceId(id);event.setType(ExecuteType.SELECT);
        event.setParams("123");event.setBoundSql("select 123");
        event.setSql("select 'secret', 123 from orders where id = ?");
        return event;
    }
    private static TraceCompletion done(String id,int code,int ms) {
        TraceCompletion c=new TraceCompletion();
        c.setStoryInstanceId(id);c.setHttpStatus(code);c.setTotalCostMs(ms);
        return c;
    }
    @Test void delaysOnlyFilteredExecutionsAndKeepsTheirContext() {
        RemotePolicy remote=new RemotePolicy(new CaptureConfig());
        List<EventRecord> out=new ArrayList<>();
        remote.apply(policy(1,"ERROR",true));
        remote.event(sql("ok"),out::add);
        remote.event(sql("failed"),out::add);
        assertTrue(out.isEmpty());
        assertFalse(remote.complete(done("ok",200,5000),out::add));
        assertTrue(remote.complete(done("failed",500,2),out::add));
        assertEquals("failed",out.get(0).getStoryInstanceId());
        remote.apply(policy(2,"WARN",false));
        remote.event(sql("slow"),out::add);
        assertTrue(remote.complete(done("slow",200,1000),out::add));
        assertEquals("select ?, ? from orders where id = ?",out.get(1).getSql());
        assertNull(out.get(1).getBoundSql());
        assertNull(out.get(1).getParams());
        remote.apply(policy(1,"LOG",true));
        assertEquals("WARN",remote.status().getLevel());
        assertFalse(remote.parameters());
    }

    @Test void switchingToErrorsDoesNotOrphanAnExecutionAlreadySent() {
        RemotePolicy remote=new RemotePolicy(new CaptureConfig());
        List<EventRecord> out=new ArrayList<>();
        remote.event(sql("inFlight"),out::add);
        remote.apply(policy(1,"ERROR",false));
        remote.event(sql("inFlight"),out::add);
        assertEquals(2,out.size());
        assertNull(out.get(1).getParams());
        assertTrue(remote.complete(done("inFlight",200,3),out::add));
        assertFalse(remote.complete(done("different",200,3),out::add));
    }

    @Test void temporaryFullDoesNotOverrideLocalPrivacyOrRenewOnRetry() {
        CaptureConfig local=new CaptureConfig();
        local.setCaptureParameters(false);
        RemotePolicy remote=new RemotePolicy(local);
        CaptureHeartbeat.Reply next=policy(1,"ERROR",true);
        next.setServerTime(1000);next.setFullUntil(31000);
        remote.apply(next);
        assertFalse(remote.parameters());
        assertNotNull(remote.status().getRejectionReason());
        assertEquals("LOG",remote.status().getLevel());
        next.setDesiredRevision(2);next.setServerTime(32000);
        remote.apply(next);
        assertEquals("ERROR",remote.status().getLevel());
        next.setFullUntil(46000);
        remote.apply(next);
        assertEquals("ERROR",remote.status().getLevel());
    }
}
