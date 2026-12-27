package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static com.dlz.lens.admin.workspace.ExecutionView.*;

/** Shared scope and ordering for issues, history, data access and business drilldowns. */
public final class Workbench implements AutoCloseable {
    private final AdminEventProcessor collector;
    private final TraceSearchService filters;
    private final BusinessCatalog catalog;
    private final WorkbenchDemo demo;
    private final Map<RequestTrace,ExecutionView> cache = Collections.synchronizedMap(new WeakHashMap<>());
    private final AtomicLong sequence = new AtomicLong(System.currentTimeMillis());
    private final long slow;
    public final WorkbenchData data;
    public final StoryNotes notes;
    static final Comparator<RequestTrace> ORDER=Comparator.comparingLong(RequestTrace::getStartTime).reversed()
            .thenComparing(t->text(t.getStoryInstanceId()));

    public Workbench(AdminEventProcessor collector, LensAdminProperties properties, EvidenceDatabase db, BusinessCatalog catalog) {
        this.collector=collector;
        this.catalog=catalog;
        filters=new TraceSearchService(collector.getStorage(),collector.getStoryEngine().getCompiler(),
                collector.getStoryEngine().getBuildIdentity()).slowRequests(properties.getSlowRequestThresholdMs());
        slow=Math.max(1,properties.getSlowRequestThresholdMs());
        data=new WorkbenchData(collector,db,this,catalog,properties.isDemoEnabled());
        notes=new StoryNotes(this,db);
        collector.addTraceFinalizationListener(t->cache.remove(t));
        collector.setWorkbench(this);
        if(catalog!=null) catalog.bindWorkbench(this,properties.isDemoEnabled());
        demo=properties.isDemoEnabled()?new WorkbenchDemo(collector,db,catalog):null;
        if(demo!=null) demo.describeSamples(this);
        data.start();
    }
    public void close() { data.close(); }
    public static RequestTrace exact(AdminEventProcessor collector,String id) {
        if(id==null || id.isBlank()) return null;
        var wb=collector.getWorkbench();
        if(wb!=null && wb.data.hidden(id)) return null;
        RequestTrace t=collector.getStorage().getTrace(id);
        if(t!=null && id.equals(t.getStoryInstanceId())) return t;
        if(wb==null) return null;
        if(wb.demo!=null && wb.demo.get(id)!=null) return wb.demo.get(id);
        return wb.data.retained(id);
    }
    ExecutionView view(RequestTrace t) {
        if(!t.isEvidenceFinalized()) return new ExecutionView(t,collector.getStoryEngine().getCompiler(),slow,0);
        return cache.computeIfAbsent(t,k->new ExecutionView(k,collector.getStoryEngine().getCompiler(),slow,sequence.incrementAndGet()));
    }
    public void describe(RequestTrace t,Map<String,Object> result) {
        ExecutionView v=view(t);
        v.describe(result);
        result.put("eventSteps",v.steps);
        result.put("rolledBackEventIds",v.rolledBack);
        result.put("favorite",data.favorite(t.getStoryInstanceId()));
    }
    public static boolean matchesDigest(RequestTrace t,SqlRecord r,String id){
        return id==null || id.equals(ExecutionView.digest(t,r));
    }
    static boolean match(String wanted,String value) {
        return wanted==null || wanted.isBlank() || wanted.equals(value);
    }
    List<RequestTrace> retained() {
        Map<String,RequestTrace> all=new LinkedHashMap<>();
        for(var t:data.history()) all.put(t.getStoryInstanceId(),t);
        if(demo!=null) for(var t:demo.rows()) all.put(t.getStoryInstanceId(),t);
        for(var t:collector.getStorage().getAllTraces()) all.put(t.getStoryInstanceId(),t);
        return all.values().stream().filter(t->t.getStoryInstanceId()!=null && !data.hidden(t.getStoryInstanceId()))
                .sorted(ORDER).toList();
    }
    void removeSamples(Collection<String> ids) {
        if(demo!=null) ids.forEach(demo::remove);
    }
    public List<Map<String,Object>> withExampleClient(List<Map<String,Object>> clients, String app) {
        if(demo==null || !match(app,WorkbenchDemo.APP) || demo.rows().isEmpty()) return clients;
        var result=new ArrayList<>(clients);
        result.add(Map.of("appName",WorkbenchDemo.APP,"instanceId",WorkbenchDemo.CLIENT,
                "clientId","lens-sample","online",false,"state","DEMO","demo",true));
        return result;
    }
    private boolean matches(RequestTrace t,TraceSearchQuery q) {
        return filters.matches(t,q) && match(q.getStoryId(),view(t).story)
                && match(q.getIssueKey(),view(t).issueKey)
                && (q.getTableKey()==null || view(t).sql.stream().anyMatch(h->h.tables().containsKey(q.getTableKey()) && sqlMatches(t,h,q)))
                && (!q.isFavoriteOnly() || data.favorite(t.getStoryInstanceId()));
    }
    private static boolean sqlMatches(RequestTrace t,Sql hit,TraceSearchQuery q) {
        if(!match(q.getDataSource(),hit.dataSource()) || !match(q.getOperation(),hit.operation())) return false;
        if(text(q.getSqlKeyword()).isBlank()) return true;
        String index=String.join(" ",hit.template(),hit.location(),hit.dataSource(),BusinessCatalog.route(t),
                text(t.getRequestMethod()),text(t.getEntryMethodName())).toLowerCase(Locale.ROOT);
        for(String part:q.getSqlKeyword().toLowerCase(Locale.ROOT).strip().split("\\s+"))
            if(!index.contains(part)) return false;
        return true;
    }
    private List<RequestTrace> scoped(TraceSearchQuery q) {
        filters.validate(q,500);
        return retained().stream().filter(t->matches(t,q)).toList();
    }
    Map<String,Object> summary(RequestTrace t) {
        var item=TraceSearchService.summary(t);
        var v=view(t);
        v.describe(item);
        item.put("favorite",data.favorite(t.getStoryInstanceId()));
        item.put("storyTitle",notes.title(v.story));
        item.put("method",t.getRequestMethod());
        item.put("handler",String.join(".",java.util.stream.Stream.of(t.getEntryClassName(),t.getEntryMethodName())
                .filter(Objects::nonNull).toList()));
        return item;
    }
    public Map<String,Object> search(TraceSearchQuery q) {
        if(q.isRepresentative()) return filters.search(q);
        filters.validate(q,500);
        var all=retained();
        var list=all.stream().filter(t->matches(t,q)).toList();
        if(q.getSinceWatermark()!=null && q.getSinceWatermark()<0) throw new IllegalArgumentException();
        List<Map<String,Object>> rows=new ArrayList<>();
        for(RequestTrace t:list.stream().skip(q.getOffset()).limit(q.getLimit()).toList()) {
            var row=summary(t);
            if(q.getTableKey()!=null) {
                var hits=view(t).sql.stream().filter(h->h.tables().containsKey(q.getTableKey()) && sqlMatches(t,h,q)).toList();
                var hit=hits.get(0);
                row.put("matchCount",hits.size()); row.put("template",hit.template());
                row.put("location",hit.location()); row.put("focusEventId",hit.eventId());
            }
            rows.add(row);
        }
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("traces",rows); out.put("total",list.size()); out.put("retainedCount",all.size());
        out.put("offset",q.getOffset()); out.put("limit",q.getLimit());
        out.put("hasMore",q.getOffset()+rows.size()<list.size()); out.put("scope","RETAINED_REQUESTS");
        out.put("storage",data.persistent()?"PERSISTENT":"MEMORY");
        out.put("favoriteCount",list.stream().filter(t->data.favorite(t.getStoryInstanceId())).count());
        out.put("applications",all.stream().map(RequestTrace::getAppName).filter(Objects::nonNull).distinct().sorted().toList());
        if(q.isIncludeOptions()) {
            // Keep selectors stable across filters and across the 500-row display limit.
            var clients=new TreeSet<String>();
            var builds=new TreeMap<String,String>();
            for (var t:all) if(match(q.getAppName(),t.getAppName())) {
                if(!text(t.getInstanceId()).isBlank()) clients.add(t.getInstanceId());
                if(!text(t.getBuildId()).isBlank()) builds.putIfAbsent(t.getBuildId(),
                        text(t.getBuildVersion()).isBlank()?t.getBuildId():t.getBuildVersion());
            }
            out.put("instanceIds",clients);
            out.put("builds",builds);
        }
        out.put("asOf",System.currentTimeMillis());
        out.put("newCount",q.getSinceWatermark()==null?0:list.stream().filter(t->view(t).watermark>q.getSinceWatermark()).count());
        out.put("watermark",sequence.get());
        return out;
    }
    public Map<String,Object> applications(Long from, Long to, String keyword, List<Map<String,Object>> clients) {
        if (from != null && to != null && from > to) throw new IllegalArgumentException("Invalid time range");
        String term = text(keyword).strip().toLowerCase(Locale.ROOT);
        Map<String,ApplicationOverview> apps = new TreeMap<>();
        java.util.function.Function<String,ApplicationOverview> add = name ->
                apps.computeIfAbsent(name, key -> new ApplicationOverview(key,term));
        if (catalog != null) catalog.applicationNames().forEach(add::apply);
        for (var client : clients) {
            String name = text(client.get("appName"));
            if (!name.isBlank()) add.apply(name).search(text(client.get("instanceId")));
        }
        for (var trace : retained()) {
            String name = trace.getAppName();
            if (name != null && !name.isBlank()) add.apply(name).accept(trace,this,from,to);
        }
        var rows = apps.values().stream().filter(ApplicationOverview::matches).map(ApplicationOverview::row).toList();
        return Map.of("items",rows,"applications",apps.keySet(),"clients",clients);
    }

    /** Include partial HTTP captures in the entry list even when there is no complete story yet. */
    public Map<String,Object> interfaces(TraceSearchQuery q) {
        q.setTriggerType("HTTP");
        var traces = scoped(q).stream().filter(ApplicationOverview::hasInterface).toList();
        Map<String,Map<String,Object>> entries = new LinkedHashMap<>();
        for (var trace : traces) {
            var id = view(trace).entry;
            entries.computeIfAbsent(id, key -> Map.of("entryId",key,"appName",text(trace.getAppName()),
                    "route",trace.getRouteTemplate(),"method",text(trace.getRequestMethod()),
                    "buildId",text(trace.getBuildId())));
        }
        var result = stories(q.getAppName(),null,q.getBuildId(),null,traces,List.of());
        return Map.of("entries",entries.values(),"items",result.get("items"),"total",entries.size());
    }

    public Map<String,Object> issues(TraceSearchQuery q,String kind) {
        if(!Set.of("ALL","ERROR","BUSINESS_FAILURE","SLOW").contains(kind)) throw new IllegalArgumentException();
        var rows=scoped(q);
        Map<String,List<RequestTrace>> groups=new LinkedHashMap<>();
        for(var t:rows) if(!view(t).kind.isEmpty()) groups.computeIfAbsent(view(t).issueKey,k->new ArrayList<>()).add(t);
        Map<String,Integer> counts=new LinkedHashMap<>();
        counts.put("ALL",0);
        List<Map<String,Object>> result=new ArrayList<>();
        int total=0;
        for(var group:groups.values()) {
            var t=group.get(0);
            var v=view(t);
            counts.merge(v.kind,group.size(),Integer::sum);
            counts.merge("ALL",group.size(),Integer::sum);
            if(!"ALL".equals(kind) && !match(kind,v.kind)) continue;
            total+=group.size();
            var row=summary(t);
            row.put("latestExecution",summary(t)); row.put("lastSeenAt",t.getStartTime()); row.put("occurrenceCount",group.size());
            result.add(row);
        }
        return Map.of("items",result.stream().limit(500).toList(),"counts",counts,"total",result.size(),
                "executionCount",total,"retainedCount",rows.size(),"asOf",System.currentTimeMillis());
    }

    public Map<String,Object> aggregates(TraceSearchQuery q,boolean tables,String sort,int limit) {
        if(limit<1 || limit>500 || !Set.of("cost","count","avg").contains(sort)) throw new IllegalArgumentException();
        Map<String,Aggregate> stats=new LinkedHashMap<>();
        for(var t:scoped(q)) for(var h:view(t).sql) {
            if(!sqlMatches(t,h,q)) continue;
            if(tables) h.tables().forEach((k,name)->{
                if(name.toLowerCase(Locale.ROOT).contains(text(q.getTableName()).toLowerCase(Locale.ROOT)))
                    stats.computeIfAbsent(k,x->new Aggregate(k,name,h)).add(t,h);
            });
            else stats.computeIfAbsent(h.digestId(),x->new Aggregate(x,null,h)).add(t,h);
        }
        var list=stats.values().stream().sorted(Comparator.comparingLong((Aggregate a)->a.metric(sort)).reversed())
                .limit(limit).map(Aggregate::map).toList();
        return Map.of(tables?"tables":"digests",list,"total",stats.size());
    }
    private static final class Aggregate {
        final String id,table;
        final Sql hit;
        final Set<String> ids=new HashSet<>(), operations=new TreeSet<>(), entries=new TreeSet<>();
        final Set<String> locations=new LinkedHashSet<>();
        long count,cost,max,latest;
        Aggregate(String id,String table,Sql hit){this.id=id;this.table=table;this.hit=hit;}
        void add(RequestTrace t,Sql h) {
            ids.add(t.getStoryInstanceId()); entries.add(BusinessCatalog.entryId(t)); operations.add(h.operation());
            if(!h.location().isBlank()) locations.add(h.location());
            count++; cost+=h.costMs(); max=Math.max(max,h.costMs()); latest=Math.max(latest,t.getStartTime());
        }
        long metric(String sort){return "cost".equals(sort)?cost:"avg".equals(sort)?cost/count:count;}
        Map<String,Object> map() {
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("dataSource",hit.dataSource()); row.put("sqlCount",count); row.put("count",count);
            row.put("sqlCostMs",cost); row.put("totalCostMs",cost); row.put("avgCostMs",cost/count); row.put("maxCostMs",max);
            row.put("executionCount",ids.size()); row.put("lastSeenAt",latest);
            if(table!=null) {
                row.put("tableName",table); row.put("tableKey",id); row.put("operations",operations); row.put("entries",entries);
            } else {
                row.put("locationCount",locations.size());
                if(locations.size()==1) row.put("location",locations.iterator().next());
                row.put("digestId",id); row.put("template",hit.template()); row.put("operationType",hit.operation());
                row.put("digest",hit.template()); row.put("sampleSql",hit.template());
            }
            return row;
        }
    }
    public Map<String,Object> tableExecutions(TraceSearchQuery q,String tableKey,boolean includeSql) {
        return executions(q,h->h.tables().containsKey(tableKey),includeSql);
    }
    public Map<String,Object> executions(TraceSearchQuery q,String digestId,boolean includeSql) {
        return executions(q,h->digestId.equals(h.digestId()),includeSql);
    }
    private Map<String,Object> executions(TraceSearchQuery q,java.util.function.Predicate<Sql> match,boolean includeSql) {
        var list=new ArrayList<Map<String,Object>>();
        Set<String> stories=new HashSet<>();
        long count=0,cost=0,total=0;
        for(var t:scoped(q)) {
            var v=view(t);
            var hits=v.sql.stream().filter(h->match.test(h) && sqlMatches(t,h,q)).toList();
            if(hits.isEmpty()) continue;
            long elapsed=hits.stream().mapToLong(Sql::costMs).sum();
            if(!v.story.isBlank()) stories.add(v.story);
            count+=hits.size(); cost+=elapsed; total++;
            if(list.size()>=500) continue;
            var first=hits.get(0);
            var row=summary(t);
            row.put("matchCount",hits.size()); row.put("sqlCostMs",elapsed); row.put("template",first.template());
            row.put("location",first.location());
            row.put("firstEventId",first.eventId()); row.put("stepId",v.steps.get(first.eventId()));
            if(includeSql) t.getRecords().stream().filter(r->first.eventId().equals(r.getId())).findFirst()
                    .ifPresent(r->row.put("statement",CaseSql.retained(r)));
            list.add(row);
        }
        return Map.of("executions",list,"total",total,"hasMore",total>list.size(),"storyCount",stories.size(),"sqlCount",count,"sqlCostMs",cost);
    }

    public record Path(String storyId,String entryId,String appName,String buildId,String buildVersion,String route,
                       String method,String pathId,List<Map<String,String>> steps) {}
    Path path(RequestTrace t) {
        var v=view(t);
        var steps=new LinkedHashMap<String,Map<String,String>>();
        for(var r:t.getRecords()) {
            var step=v.steps.get(r.getId());
            if(step==null) continue;
            String kind=text(r.getType());
            String template=sql(r)?template(r):text(r.getOperationType());
            if(!sql(r) && r.getSql()!=null && (kind.equals("METHOD") || kind.equals("HTTP"))) template=r.getSql();
            steps.putIfAbsent(step,Map.of("stepId",step,"kind",kind,"template",template,"location",location(r)));
        }
        return new Path(v.story,v.entry,text(t.getAppName()),text(t.getBuildId()),text(t.getBuildVersion()),
                t.getRouteTemplate()!=null?t.getRouteTemplate():text(t.getEntryClassName())+"."+text(t.getEntryMethodName()),
                text(t.getRequestMethod()),text(t.getCatalogPathId()),new ArrayList<>(steps.values()));
    }
    public Map<String,Object> stories(String app,String entry,String build,String story) {
        return stories(app,entry,build,story,retained(),data.emptyPaths());
    }
    private Map<String,Object> stories(String app,String entry,String build,String story,
                                       List<RequestTrace> traces,List<Path> emptyPaths) {
        Map<String,Path> paths=new LinkedHashMap<>();
        Map<String,Set<String>> builds=new LinkedHashMap<>();
        Map<String,Long> last=new HashMap<>();
        Map<String,Integer> sizes=new HashMap<>();
        for(var t:traces) {
            if(!match(app,t.getAppName()) || !match(build,t.getBuildId())) continue;
            var v=view(t);
            if(v.story.isEmpty() || !match(entry,v.entry) || !match(story,v.story)) continue;
            paths.computeIfAbsent(v.story,k->path(t));
            last.putIfAbsent(v.story,t.getStartTime());
            sizes.merge(v.story,1,Integer::sum);
            builds.computeIfAbsent(v.story,k->new LinkedHashSet<>()).add(text(t.getBuildId()));
        }
        for(var path:emptyPaths) {
            String id=path.storyId();
            if(!match(app,path.appName()) || !match(build,path.buildId()) || !match(entry,path.entryId()) || !match(story,id)) continue;
            paths.putIfAbsent(id,path);
            builds.computeIfAbsent(id,k->new LinkedHashSet<>()).add(path.buildId());
        }
        var result=new ArrayList<Map<String,Object>>();
        paths.forEach((id,path)->{
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("appName",path.appName()); row.put("entryId",path.entryId()); row.put("pathId",path.pathId());
            row.put("storyId",id); row.put("title",notes.title(id)); row.put("annotation",notes.get(id,""));
            row.put("builds",builds.get(id)); row.put("buildId",path.buildId()); row.put("buildVersion",path.buildVersion());
            var note=notes.get(id,"");
            row.put("titleSource",note.source());
            row.put("stepCount",path.steps().size());
            if(story==null) {
                // Search the same placeholder-only steps displayed by the story view.
                row.put("stepIndex",path.steps().stream().map(step->
                        step.get("template")+" "+step.get("location")+" "+text(notes.get(id,step.get("stepId")).content().get("label")))
                        .distinct().toList());
            }
            row.put("pendingCount",notes.pendingCount(id));
            row.put("executionCount",sizes.getOrDefault(id,0)); row.put("lastSeenAt",last.getOrDefault(id,0L));
            row.put("route",path.route()); row.put("method",path.method());
            if(story!=null) row.put("steps",path.steps().stream().map(step->{
                Map<String,Object> item=new LinkedHashMap<>(step);
                item.put("annotation",notes.get(id,step.get("stepId")));
                return item;
            }).toList());
            result.add(row);
        });
        return Map.of("items",result,"total",result.size());
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> story(String id,String build) {
        if(id==null || id.isBlank()) throw new IllegalArgumentException();
        var rows=(List<Map<String,Object>>)stories(null,null,build,id).get("items");
        if(rows.isEmpty()) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        return rows.get(0);
    }
}
