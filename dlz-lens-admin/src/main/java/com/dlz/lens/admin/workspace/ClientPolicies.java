package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.protocol.transport.CaptureHeartbeat;
import com.dlz.lens.protocol.transport.EventBatch;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static com.dlz.lens.admin.workspace.ExecutionView.*;

public final class ClientPolicies {
    public record Policy(String appName,String instanceId,long revision,String level,boolean pushParameters,long fullUntil) {}
    public record Command(long expectedRevision,String level,boolean pushParameters,String temporaryAction) {}
    private record Live(CaptureHeartbeat status,long received) {}
    private final WorkbenchStore store;
    private final Map<String,Policy> policies;
    private final Map<String,Map<String,Live>> live=new LinkedHashMap<>();
    private final long slowMs;
    private static final long TTL=90000;
    private static final Set<String> LEVELS=Set.of("ERROR","WARN","LOG");
    public ClientPolicies(EvidenceDatabase database,long slowMs) {
        store=new WorkbenchStore(database,"capture");this.slowMs=slowMs;
        policies=new ConcurrentHashMap<>(store.all(Policy.class));
    }
    private String id(String app,String instance){return key(text(app),text(instance));}
    private Policy desired(String id,Live active) {
        var policy=policies.get(id);
        if(policy!=null || active==null) return policy;
        var h=active.status();
        return new Policy(h.getAppName(),h.getInstanceId(),0,h.getBaseLevel(),h.isPushParameters(),0);
    }
    private List<Live> online(String id,long now) {
        return live.getOrDefault(id,Map.of()).values().stream().filter(l->now-l.received()<TTL).toList();
    }
    public synchronized CaptureHeartbeat.Reply heartbeat(CaptureHeartbeat h) {
        for(String field:new String[]{h.getAppName(),h.getBootId(),h.getInstanceId()})
            if(field==null || field.isBlank() || field.length()>200 || field.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        if(!LEVELS.contains(text(h.getBaseLevel())) || !LEVELS.contains(text(h.getLevel()))) throw new IllegalArgumentException();
        long now=System.currentTimeMillis();
        String id=id(h.getAppName(),h.getInstanceId());
        var boots=live.computeIfAbsent(id,k->new LinkedHashMap<>());
        boots.values().removeIf(l->now-l.received()>=TTL);
        var previous=boots.get(h.getBootId());
        if(previous==null && boots.size()>=32) throw new IllegalArgumentException();
        if(previous==null || previous.status().getAppliedRevision()<=h.getAppliedRevision()) boots.put(h.getBootId(),new Live(h,now));
        while(live.size()>2000) live.remove(live.keySet().iterator().next());
        var reply=new CaptureHeartbeat.Reply();
        reply.setServerTime(now); reply.setSlowRequestMs(slowMs);
        var policy=policies.get(id);
        if(boots.size()==1 && policy!=null && h.getAppliedRevision()<policy.revision()) {
            reply.setLevel(policy.level());reply.setPushParameters(policy.pushParameters());
            reply.setDesiredRevision(policy.revision());reply.setFullUntil(policy.fullUntil());
        }
        return reply;
    }
    public synchronized Policy change(String id,Command c) {
        long now=System.currentTimeMillis();
        var online=online(id,now);
        if(online.size()>1) throw new ResponseStatusException(HttpStatus.CONFLICT);
        Live active=online.isEmpty()?null:online.get(0);
        var old=desired(id,active!=null?active:live.getOrDefault(id,Map.of()).values().stream().findFirst().orElse(null));
        if(old==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if(old.revision()!=c.expectedRevision()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if(!LEVELS.contains(text(c.level()))) throw new IllegalArgumentException();
        long until=old.fullUntil()>now?old.fullUntil():0;
        switch(text(c.temporaryAction())) {
            case "START_30M" -> {
                if(active==null || "LOG".equals(c.level())) throw new IllegalArgumentException();
                until=now+1800000;
            }
            case "STOP" -> until=0;
            case "","KEEP" -> {}
            default -> throw new IllegalArgumentException();
        }
        var next=new Policy(old.appName(),old.instanceId(),old.revision()+1,c.level(),c.pushParameters(),until);
        store.put(id,next); policies.put(id,next);
        return next;
    }
    public boolean block(EventBatch batch) {
        if(policies.isEmpty()) return false;
        String app=batch.getBuildIdentity()==null?batch.getAppName():batch.getBuildIdentity().getAppName();
        var policy=policies.get(id(app,batch.getInstanceId()));
        return policy!=null && !policy.pushParameters();
    }
    public synchronized List<Map<String,Object>> clients(String app,List<Map<String,Object>> legacy) {
        long now=System.currentTimeMillis();
        Map<String,Map<String,Object>> rows=new LinkedHashMap<>();
        for(var row:legacy) {
            if(!Workbench.match(app,text(row.get("appName")))) continue;
            var copy=new LinkedHashMap<>(row);
            String id=id(text(row.get("appName")),text(row.get("instanceId")));
            copy.put("online",!Boolean.TRUE.equals(row.get("stale")));copy.put("clientId",id);
            copy.put("capabilities",List.of());
            copy.put("reason","客户端不支持远程策略");
            copy.put("state","UNSUPPORTED");copy.put("lastHeartbeatAt",row.get("receivedAt"));
            rows.put(id,copy);
        }
        Set<String> ids=new TreeSet<>(policies.keySet()); ids.addAll(live.keySet());
        for(String id:ids) {
            var active=online(id,now);
            var latest=live.getOrDefault(id,Map.of()).values().stream().max(Comparator.comparingLong(Live::received)).orElse(null);
            var p=desired(id,latest);
            if(p==null || !Workbench.match(app,p.appName())) continue;
            var row=new LinkedHashMap<String,Object>();
            row.put("clientId",id);row.put("appName",p.appName()); row.put("instanceId",p.instanceId());
            row.put("desired",p);row.put("online",!active.isEmpty());row.put("lastHeartbeatAt",latest==null?0:latest.received());
            var h=latest==null?null:latest.status();
            row.put("applied",h);
            if(h!=null) {row.put("bootId",h.getBootId());row.put("buildId",h.getBuildId());}
            String state=active.isEmpty()?"OFFLINE":active.size()>1?"CONFLICT":
                    h.getAppliedRevision()!=p.revision()?"PENDING":!text(h.getRejectionReason()).isEmpty()?"RESTRICTED":
                    h.getFullUntil()>0 && h.getFullUntil()<=now?"PENDING":"APPLIED";
            row.put("capabilities",List.of("LEVEL","PARAMETERS","TEMPORARY"));
            row.put("reason",switch(state) {
                case "CONFLICT" -> "同一实例 ID 对应多个在线进程";
                case "RESTRICTED" -> h.getRejectionReason();
                default -> "";
            });
            row.put("state",state);
            rows.put(id,row);
        }
        return new ArrayList<>(rows.values());
    }
}
