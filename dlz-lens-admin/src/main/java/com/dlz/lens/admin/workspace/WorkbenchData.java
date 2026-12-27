package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.*;
import static com.dlz.lens.admin.workspace.ExecutionView.*;

/** Protects the original execution identity independently of the bounded event ring and snapshot exports. */
public final class WorkbenchData {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(WorkbenchData.class);
    public record Favorite(RequestTrace trace,long favoritedAt) {}
    public record Target(String appName,String target,String targetId,boolean keepLatestPerStory) {}
    record Plan(Target target,Set<String> ids,Set<String> pinned,Set<String> latest,Set<String> remove,String blocked) {}
    record Preview(Plan plan,long expires) {}
    public record Removal(String operationId,String planId,String requestId,Target target,Set<String> ids,
                          List<Workbench.Path> paths,long undoUntil,int keptCount) {}
    private final AdminEventProcessor collector;
    private final Workbench wb;
    private final boolean persistent;
    boolean persistent(){return persistent;}
    private final BusinessCatalog catalog;
    private final WorkbenchStore favorites,tasks,paths;
    private final Map<String,Favorite> pinned=new ConcurrentHashMap<>();
    private final Map<String,Workbench.Path> empty;
    private final Map<String,Removal> pending;
    private final Map<String,Long> undone=new HashMap<>();
    private final Map<String,Preview> plans=new LinkedHashMap<>();
    private final Set<String> hidden=ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor(r->{
        Thread t=new Thread(r,"lens-workbench-cleanup");t.setDaemon(true);return t;
    });
    WorkbenchData(AdminEventProcessor collector,EvidenceDatabase db,Workbench wb,BusinessCatalog catalog,boolean demoEnabled) {
        this.collector=collector;this.wb=wb;this.catalog=catalog;this.persistent=db!=null;
        favorites=new WorkbenchStore(db,"favorites");
        tasks=new WorkbenchStore(db,"removals"); paths=new WorkbenchStore(db,"paths");
        favorites.all(Favorite.class).values().forEach(f->pinned.put(f.trace().getStoryInstanceId(),f));
        empty=new ConcurrentHashMap<>(paths.all(Workbench.Path.class));
        if(!demoEnabled) {
            pinned.values().removeIf(f->WorkbenchDemo.isSample(f.trace().getAppName(),f.trace().getBuildId()) &&
                    WorkbenchDemo.CLIENT.equals(f.trace().getInstanceId()));
            empty.values().removeIf(p->WorkbenchDemo.isSample(p.appName(),p.buildId()));
        }
        pending=new ConcurrentHashMap<>(tasks.all(Removal.class));
        pending.values().forEach(r->hidden.addAll(r.ids()));
    }
    void start(){
        worker.scheduleWithFixedDelay(()->{
            for(var task:pending.values()) if(task.undoUntil()<=System.currentTimeMillis())
                try { finish(task); } catch(RuntimeException failure) { LOG.warn("Cleanup {} will retry",task.operationId(),failure); }
        },1,2,TimeUnit.SECONDS);
    }
    public void close(){worker.shutdownNow();}
    boolean hidden(String id){return hidden.contains(id);}
    public boolean favorite(String id){return id!=null && pinned.containsKey(id);}
    RequestTrace retained(String id){var f=pinned.get(id);return f==null?null:f.trace();}
    List<RequestTrace> history(){return pinned.values().stream().map(Favorite::trace).toList();}
    List<Workbench.Path> emptyPaths(){
        var all=new ArrayList<>(empty.values());
        for(var task:pending.values()) if(task.target().target().equals("EXECUTION")) all.addAll(task.paths());
        all.removeIf(p->pending.values().stream().anyMatch(r->drop(r.target(),p)));
        return all;
    }
    private static boolean drop(Target t,Workbench.Path p){
        return !t.keepLatestPerStory() && p.appName().equals(t.appName()) &&
                (t.target().equals("STORY") && p.storyId().equals(t.targetId()) ||
                t.target().equals("BUILD") && p.buildId().equals(t.targetId()));
    }
    public Set<String> protection(String app,boolean full) {
        Set<String> ids=new HashSet<>();
        for(var f:pinned.values()) if(app==null || app.equals(f.trace().getAppName())) ids.add(f.trace().getStoryInstanceId());
        if(full && !ids.isEmpty() || !pending.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return ids;
    }
    public Map<String,Object> favorite(String id,boolean on) {
        synchronized(collector) {
            if(on && !favorite(id)) {
                var t=Workbench.exact(collector,id);
                if(t==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                if(!t.isEvidenceFinalized()) throw new ResponseStatusException(HttpStatus.CONFLICT);
                // SqlRecord.caseSql is transient. Pinning never extends the lifetime of raw parameters.
                var f=new Favorite(WorkbenchStore.decode(WorkbenchStore.encode(t),RequestTrace.class),System.currentTimeMillis());
                favorites.put(key(id),f);pinned.put(id,f);
            } else if(!on && favorite(id)) {
                favorites.remove(key(id));
                collector.getStorage().releaseFavorite(pinned.remove(id).trace());
            }
            return Map.of("favorite",on,"favoritedAt",on?pinned.get(id).favoritedAt():0L);
        }
    }
    private boolean matchTarget(Target x,RequestTrace t){
        if(!x.appName().equals(t.getAppName())) return false;
        return switch(x.target()){
            case "STORY" -> x.targetId().equals(wb.view(t).story);
            case "BUILD" -> x.targetId().equals(t.getBuildId());
            case "EXECUTION" -> x.targetId().equals(t.getStoryInstanceId());
            default -> throw new IllegalArgumentException();
        };
    }
    private Plan plan(Target target) {
        if(text(target.appName()).isBlank() || text(target.targetId()).isBlank() || target.target()==null) throw new IllegalArgumentException();
        var ids=new LinkedHashSet<String>();var protect=new HashSet<String>();var last=new LinkedHashMap<String,String>();
        boolean single=target.target().equals("EXECUTION");
        String blocked="";
        for(var t:wb.retained()) if(matchTarget(target,t)){
            String id=t.getStoryInstanceId();
            ids.add(id);
            if(favorite(id)) protect.add(id);
            String story=wb.view(t).story;
            if(!t.isEvidenceFinalized()) blocked="包含正在采集的执行";
            if(!single && target.keepLatestPerStory()) last.putIfAbsent(story.isEmpty()?id:story,id);
        }
        boolean registered=catalog!=null && target.target().equals("BUILD") && catalog.hasBuild(target.appName(),target.targetId());
        if(ids.isEmpty() && !registered && emptyPaths().stream().noneMatch(p->drop(target,p))) blocked="没有可删除的记录";
        if(!protect.isEmpty() && (single || !target.keepLatestPerStory())) blocked="包含已收藏记录，请先取消收藏";
        var remove=new HashSet<>(ids);
        remove.removeAll(protect);remove.removeAll(last.values());
        return new Plan(target,ids,protect,Set.copyOf(last.values()),remove,blocked);
    }
    public Map<String,Object> preview(Target target) {
        synchronized(collector) {
            Plan p=plan(target);
            String id=UUID.randomUUID().toString();
            long now=System.currentTimeMillis();
            plans.values().removeIf(v->v.expires()<now);
            if(plans.size()>=100) plans.remove(plans.keySet().iterator().next());
            plans.put(id,new Preview(p,now+60000));
            return Map.of("planId",id,"expiresAt",now+60000,"matched",p.ids().size(),"willDelete",p.remove().size(),
                    "keptLatest",p.latest().size(),"keptFavorites",p.pinned().size(),"keptTotal",p.ids().size()-p.remove().size(),
                    "affectedStories",wb.retained().stream().filter(t->p.ids().contains(t.getStoryInstanceId()))
                            .map(t->wb.view(t).story).filter(idValue->!idValue.isEmpty()).distinct().count(),
                    "blockedReason",p.blocked());
        }
    }
    public Map<String,Object> confirm(String id,String request) {
        synchronized(collector) {
            for(var r:pending.values()) if(r.planId().equals(id)&&r.requestId().equals(request)) return result(r);
            var previous=plans.remove(id);
            long now=System.currentTimeMillis();
            if(previous==null || text(request).isBlank() || previous.expires()<=now) throw new ResponseStatusException(HttpStatus.CONFLICT);
            var p=previous.plan();
            if(!p.blocked().isEmpty() || !p.equals(plan(p.target()))) throw new ResponseStatusException(HttpStatus.CONFLICT);
            List<Workbench.Path> affected=new ArrayList<>();
            var seen=new HashSet<String>();
            for(var t:wb.retained()) if(p.remove().contains(t.getStoryInstanceId()) && !wb.view(t).story.isEmpty()
                    && seen.add(key(wb.view(t).story,text(t.getBuildId())))) affected.add(wb.path(t));
            var task=new Removal(UUID.randomUUID().toString(),id,request,p.target(),p.remove(),affected,now+15000,p.ids().size()-p.remove().size());
            tasks.put(task.operationId(),task); pending.put(task.operationId(),task); hidden.addAll(task.ids());
            return result(task);
        }
    }
    private Map<String,Object> result(Removal r) {
        return Map.of("operationId",r.operationId(),"deletedCount",r.ids().size(),"keptCount",r.keptCount(),"undoUntil",r.undoUntil());
    }
    public void undo(String id) {
        synchronized(collector) {
            undone.values().removeIf(expiry->expiry<=System.currentTimeMillis());
            if(undone.containsKey(id)) return;
            var r=pending.get(id);
            if(r==null || r.undoUntil()<=System.currentTimeMillis()) throw new ResponseStatusException(HttpStatus.GONE);
            release(r);
            undone.put(id,r.undoUntil());
        }
    }
    private void release(Removal r) {
        tasks.remove(r.operationId());pending.remove(r.operationId());hidden.removeAll(r.ids());
    }
    void finish(Removal r) {
        synchronized(collector) {
            if(!pending.containsKey(r.operationId())) return;
            var target=r.target();
            collector.removeExecutions(target.appName(),r.ids());
            wb.removeSamples(r.ids());
            var touched=new HashSet<String>();
            for(var p:r.paths()) {
                touched.add(p.storyId());
                if(target.target().equals("EXECUTION")) {
                    String id=key(p.storyId(),p.buildId());
                    paths.put(id,p);empty.put(id,p);
                }
            }
            for(var e:List.copyOf(empty.entrySet())) if(drop(target,e.getValue())) {
                touched.add(e.getValue().storyId()); paths.remove(e.getKey()); empty.remove(e.getKey());
            }
            if(!target.keepLatestPerStory() && !target.target().equals("EXECUTION")) {
                for(String story:touched)
                    if(wb.retained().stream().noneMatch(t->wb.view(t).story.equals(story)) &&
                       empty.values().stream().noneMatch(p->p.storyId().equals(story))) wb.notes.remove(story);
                if(catalog!=null && target.target().equals("BUILD") && wb.retained().stream().noneMatch(t->matchTarget(target,t)))
                    catalog.removeBuild(target.appName(),target.targetId());
            }
            release(r);
        }
    }
}
