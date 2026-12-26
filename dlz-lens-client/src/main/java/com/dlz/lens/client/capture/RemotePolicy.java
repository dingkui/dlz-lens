package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.CaptureHeartbeat;
import com.dlz.lens.protocol.transport.ParameterPolicy;
import com.dlz.lens.protocol.transport.TraceCompletion;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One producer, one control channel. Pending groups are owned only by the drain worker. */
public final class RemotePolicy {
    private final boolean parametersAllowed;
    private final int limit;
    private final long slowSql;
    private volatile Policy policy;
    private final LinkedHashMap<String,Group> groups=new LinkedHashMap<>();
    // Preserve the delivery decision for executions already streaming when the policy changes.
    private final LinkedHashMap<String,Long> streaming=new LinkedHashMap<>();
    private final LinkedHashMap<String,Integer> overflow=new LinkedHashMap<>();
    private int pending;
    private long bytes;

    static final class Policy {
        final long revision, until, deadline, threshold;
        final String level;
        final boolean params, rejected;
        Policy(long revision,String level,boolean params,boolean rejected,long until,long ttl,long threshold) {
            this.revision=revision;this.level=level;this.params=params;this.rejected=rejected;this.until=until;
            this.deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ttl);this.threshold=threshold;
        }
        boolean temporary(){return until>0 && deadline-System.nanoTime()>0;}
        String effective(){return temporary()?"LOG":level;}
    }
    private static final class Group {
        final long started=System.nanoTime();
        final String level;
        final List<EventRecord> events=new ArrayList<>();
        boolean error, slow;
        int lost;
        long bytes;
        Group(String level){this.level=level;}
    }
    public RemotePolicy(CaptureConfig config) {
        parametersAllowed=config.isCaptureParameters();
        slowSql=config.getSlowSqlThresholdMs();
        limit=Math.max(1,config.getQueueCapacity());
        policy=new Policy(0,"LOG",parametersAllowed,false,0,0,1500);
    }
    public boolean parameters(){return policy.params;}
    public boolean controlled(){return policy.revision>0;}
    public void protect(EventRecord event) {
        if(controlled() && !parameters()) ParameterPolicy.strip(event);
    }
    public void apply(CaptureHeartbeat.Reply reply) {
        if(reply==null || reply.getDesiredRevision()<=policy.revision ||
                !Arrays.asList("ERROR","WARN","LOG").contains(reply.getLevel())) return;
        long ttl=Math.min(1800000,Math.max(0,reply.getFullUntil()-reply.getServerTime()));
        policy=new Policy(reply.getDesiredRevision(),reply.getLevel(),reply.isPushParameters() && parametersAllowed,
                reply.isPushParameters() && !parametersAllowed,reply.getFullUntil(),ttl,Math.max(1,reply.getSlowRequestMs()));
    }
    public CaptureHeartbeat status() {
        Policy p=policy;
        CaptureHeartbeat h=new CaptureHeartbeat();
        h.setBaseLevel(p.level); h.setLevel(p.effective()); h.setPushParameters(p.params);
        h.setParametersAllowed(parametersAllowed);h.setAppliedRevision(p.revision);
        h.setFullUntil(p.temporary()?p.until:0);
        if(p.rejected) h.setRejectionReason("客户端本地禁止采集参数");
        return h;
    }
    private void release(Group g){pending-=g.events.size();bytes-=g.bytes;}
    private void discard(String id,Group group) {
        release(group);
        if(overflow.size()>=limit) overflow.remove(overflow.keySet().iterator().next());
        overflow.put(id,group.lost+group.events.size());
    }
    public void expire(boolean all) {
        Iterator<Long> active=streaming.values().iterator();
        while(active.hasNext()) {
            long started=active.next();
            if(!all && System.nanoTime()-started<TimeUnit.MINUTES.toNanos(5)) break;
            active.remove();
        }
        Iterator<Map.Entry<String,Group>> it=groups.entrySet().iterator();
        while(it.hasNext()){
            Map.Entry<String,Group> entry=it.next();
            Group g=entry.getValue();
            if(!all && System.nanoTime()-g.started<TimeUnit.MINUTES.toNanos(5)) break;
            discard(entry.getKey(),g);it.remove();
        }
    }
    public void event(EventRecord r,Consumer<EventRecord> send) {
        protect(r);
        String id=r.getStoryInstanceId();
        String level=policy.effective();
        boolean slow=r.getType()!=null && r.getType().isSql() && r.getCostMs()>=slowSql;
        if(id==null || id.isEmpty()) {
            if("LOG".equals(level) || failed(r) || "WARN".equals(level) && slow) send.accept(r);
            return;
        }
        Group g=groups.get(id);
        if(g==null && ("LOG".equals(level) || streaming.containsKey(id))) {
            if(streaming.size()>=limit && !streaming.containsKey(id)) streaming.remove(streaming.keySet().iterator().next());
            streaming.putIfAbsent(id,System.nanoTime());
            send.accept(r);
            return;
        }
        if(g==null) {
            if(groups.size()>=limit) {
                String first=groups.keySet().iterator().next();
                discard(first,groups.remove(first));
            }
            g=new Group(level); groups.put(id,g);
        }
        g.error|=failed(r);g.slow|=slow;
        long size=1024L+(r.getSql()==null?0:2L*r.getSql().length())+(r.getParams()==null?0:4L*r.getParams().length())
                +(r.getCallStack()==null?0:512L*r.getCallStack().size());
        if(pending>=limit || bytes+size>32L*1024*1024 || g.events.size()>=1024){g.lost++;return;}
        g.events.add(r);pending++;bytes+=size;g.bytes+=size;
    }
    private boolean failed(EventRecord r) {
        return !r.isSuccess() || r.getType()==ExecuteType.TX && "ROLLBACK".equalsIgnoreCase(r.getOperationType());
    }
    public boolean complete(TraceCompletion c,Consumer<EventRecord> send) {
        Integer lost=overflow.remove(c.getStoryInstanceId());
        if(lost!=null) c.setDroppedEventCount(c.getDroppedEventCount()+lost);
        if(streaming.remove(c.getStoryInstanceId())!=null) return true;
        Group g=groups.remove(c.getStoryInstanceId());
        if(g!=null) release(g);
        String mode=g==null?policy.effective():g.level;
        boolean error=c.getErrorType()!=null || c.getHttpStatus()>=400 || g!=null && g.error;
        boolean slow=c.getTotalCostMs()>=policy.threshold || g!=null && g.slow;
        if(!"LOG".equals(mode) && !error && !("WARN".equals(mode) && slow)) return false;
        if(g!=null) {
            c.setDroppedEventCount(c.getDroppedEventCount()+g.lost);
            for(EventRecord event:g.events){protect(event);send.accept(event);}
        }
        return true;
    }
}
