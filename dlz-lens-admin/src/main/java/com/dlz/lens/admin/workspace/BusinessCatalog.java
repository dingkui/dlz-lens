package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.protocol.model.TriggerType;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 业务目录：以应用/构建/入口为粒度的版本化知识目录。
 *
 * <p>实现要点：</p>
 * <ul>
 * <li>仅保留态（retained）的已完成请求为实时样本计数提供依据；条目含绑定、倒排索引（sources/nodes/families/paths）、知识修订与状态（MISSING/CURRENT/UNVERIFIED/STALE）；</li>
 * <li>支持入口登记、合并、发布/确认知识修订（带乐观锁 revision 与租约 Lease 防并发覆盖）、搜索（含 n-gram 索引）与按应用移除；</li>
 * <li>持久化到 {@link EvidenceDatabase}，启动时恢复，限制条目上限。</li>
 * </ul>
 */
@Slf4j
public final class BusinessCatalog {
    private volatile Workbench workbench;
    synchronized void bindWorkbench(Workbench value, boolean demoEnabled) {
        workbench=value;
        // Preserve example annotations on disk while hiding them from the live catalog.
        if(!demoEnabled) bindings.values().stream().filter(e->e.sources.equals(Set.of("DEMO")))
                .toList().forEach(this::unpublish);
    }
    public Workbench workbench() {return workbench;}
    private static final String NS = "business-entry-v1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX = 20000;
    private final EvidenceDatabase db;
    private final Supplier<List<RequestTrace>> traces;
    private final Map<String,Entry> bindings = new ConcurrentHashMap<>();
    private final Map<String,Set<String>> postings = new ConcurrentHashMap<>();
    private final Map<String,Lease> leases = new HashMap<>();
    private record Lease(String token, long expires) {}
    public record Revision(int revision, String title, String description, String keywords,
            String source, String fingerprint, String origin, String predictedPath,
            String requestId, String digest, long at) {}
    public static final class Entry {
        public String entryId, appName, buildId, environment, triggerType, method, route, gitCommit, handler;
        public String sourceHash;
        public Set<String> sources = new TreeSet<>();
        public Set<String> nodes = new TreeSet<>();
        public Set<String> families = new TreeSet<>();
        public Set<String> paths = new TreeSet<>();
        public Revision knowledge;
        public boolean stale;
        public String key() { return hash(entryId,buildId); }
        int version() { return knowledge == null ? 0 : knowledge.revision(); }
        String state() {
            if (stale) return "STALE";
            if (knowledge == null) return "MISSING";
            return verified() ? "CURRENT" : "UNVERIFIED";
        }
        boolean verified() {
            return gitCommit != null && gitCommit.matches("(?i)[0-9a-f]{40,64}") && !buildId.contains("+dirty");
        }
    }

    public BusinessCatalog(AdminEventProcessor collector, EvidenceDatabase db) throws Exception {
        this(db,collector.getStorage()::getAllTraces);
        collector.addTraceFinalizationListener(this::observe);
        collector.addEntryRemovalListener(this::removeApplication);
        traces.get().forEach(this::observe);
    }

    BusinessCatalog(EvidenceDatabase db, Supplier<List<RequestTrace>> traces) throws Exception {
        this.db = db;
        this.traces = traces;
        if (db != null) for (var row : db.list(NS, MAX)) publish(JSON.readValue(row.getJson(),Entry.class));
    }

    private static String hash(String... values) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                String s = Objects.toString(value,"");
                md.update((s.length()+":"+s).getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String or(String s,String fallback) { return s == null || s.isBlank() ? fallback : s; }
    Collection<String> applicationNames() {
        return bindings.values().stream().map(e -> e.appName).distinct().toList();
    }
    static String route(RequestTrace t) {
        String template = t.getRouteTemplate();
        if (template != null && !template.isBlank()) return template;
        if (t.getEntryClassName()!=null) return t.getEntryClassName()+"#"+or(t.getEntryMethodName(),"unknown");
        // Do not persist untemplated raw URLs or query strings as business keys.
        return "(unmapped)";
    }
    private static String key(String app,String trigger,String method,String route) {
        return hash(app,trigger,"HTTP".equals(trigger) ? method.toUpperCase(Locale.ROOT) : "",route);
    }
    public static String entryId(RequestTrace t) {
        return key(or(t.getAppName(),"unknown"),t.getTriggerType().name(),or(t.getRequestMethod(),"UNKNOWN"),route(t));
    }
    private static Entry create(String app,String build,String trigger,String method,String route) {
        Entry e = new Entry();
        e.appName=app;
        e.buildId=build;
        e.triggerType=TriggerType.valueOf(trigger).name();
        e.method="HTTP".equals(trigger) ? method.toUpperCase(Locale.ROOT) : "";
        e.route=route;
        e.entryId=key(app,trigger,e.method,route);
        return e;
    }

    void observe(RequestTrace t) {
        observe(t,"RUNTIME");
    }

    void observe(RequestTrace t,String source) {
        if (!t.isEvidenceFinalized()) return;
        try {
            Entry e = create(or(t.getAppName(),"unknown"),or(t.getBuildId(),"unknown"),
                    t.getTriggerType().name(),or(t.getRequestMethod(),"UNKNOWN"),route(t));
            e.environment=t.getBuildEnvironment();
            e.gitCommit=t.getGitCommit();
            if (t.getEntryClassName()!=null) e.handler=t.getEntryClassName()+"#"+or(t.getEntryMethodName(),"");
            if (t.getInstanceId()!=null) e.nodes.add(t.getInstanceId());
            if (t.getObservedFamilyId()!=null) e.families.add(t.getObservedFamilyId());
            String path=t.getCatalogPathId();
            if (path!=null) e.paths.add(path);
            e.sources.add(source);
            if("DEMO".equals(source)) e.knowledge=WorkbenchDemo.entryDescription(t);
            merge(e);
        } catch (RuntimeException ex) {
            log.warn("Catalog observation failed ({})",ex.getClass().getSimpleName());
        }
    }

    private synchronized Entry merge(Entry incoming) {
        if(incoming.route.length()>500 || incoming.method.length()>30 || incoming.appName.length()>200
                || incoming.buildId.length()>200) throw new IllegalArgumentException("Invalid entry identity");
        Entry old=bindings.get(incoming.key());
        if (old == null && bindings.size()>=MAX) throw new IllegalStateException("Catalog capacity");
        if (old!=null) {
            if (old.gitCommit!=null && incoming.gitCommit!=null && !old.gitCommit.equals(incoming.gitCommit))
                throw new IllegalArgumentException("Build conflict");
            if (old.nodes.containsAll(incoming.nodes) && old.families.containsAll(incoming.families)
                    && old.sources.containsAll(incoming.sources) && old.paths.containsAll(incoming.paths)
                    && (incoming.sourceHash==null || incoming.sourceHash.equals(old.sourceHash))
                    && (incoming.handler==null || incoming.handler.equals(old.handler))
                    && (incoming.gitCommit==null || old.gitCommit!=null)
                    && (incoming.environment==null || old.environment!=null)) return old;
            incoming.stale=old.stale || old.knowledge!=null && (!old.paths.containsAll(incoming.paths)
                    || incoming.sourceHash!=null && !incoming.sourceHash.equals(old.sourceHash)
                    || incoming.handler!=null && old.handler!=null && !incoming.handler.equals(old.handler));
            incoming.sources.addAll(old.sources);
            incoming.nodes.addAll(old.nodes);
            incoming.families.addAll(old.families);
            incoming.paths.addAll(old.paths);
            incoming.knowledge=old.knowledge;
            incoming.handler=or(incoming.handler,old.handler);
            incoming.gitCommit=or(incoming.gitCommit,old.gitCommit);
            incoming.sourceHash=or(incoming.sourceHash,old.sourceHash);
            incoming.environment=or(incoming.environment,old.environment);
        }
        if(old!=null) leases.remove(incoming.key());
        save(incoming,false);
        return incoming;
    }

    private static String normal(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]","");
    }
    private static Set<String> grams(String text) {
        Set<String> result=new HashSet<>();
        String s=normal(text);
        for(int i=1;i<s.length();i++) result.add(s.substring(i-1,i+1));
        return result;
    }
    private static String searchable(Entry e) {
        Revision k=e.knowledge;
        return e.method+" "+e.route+" "+or(e.handler,"")+" "+e.appName+" "+
                (k==null ? "" : k.title()+" "+k.keywords()+" "+k.description());
    }
    private synchronized void removeApplication(String app) { removeBuild(app,null); }
    boolean hasBuild(String app,String build) {
        return bindings.values().stream().anyMatch(e->app.equals(e.appName) && build.equals(e.buildId));
    }
    synchronized void removeBuild(String app,String build) {
        var entries = bindings.values().stream().filter(e -> app.equals(e.appName) && (build==null || build.equals(e.buildId))).toList();
        if (db != null) synchronized (db) {
            db.transaction(() -> {
                for (Entry e : entries) {
                    db.delete(NS,e.key());
                    for (int i=1;i<=e.version();i++) db.delete("knowledge-history",e.key()+"."+i);
                }
                return null;
            });
        }
        entries.forEach(this::unpublish);
    }

    private void unpublish(Entry e) {
        String id = e.key();
        leases.remove(id);
        bindings.remove(id);
        for (String word : grams(searchable(e)))
            postings.computeIfPresent(word,(w,ids)->{ids.remove(id);return ids.isEmpty()?null:ids;});
    }

    private void publish(Entry e) {
        String id=e.key();
        Entry old=bindings.put(id,e);
        if (old!=null) for(String word:grams(searchable(old)))
            postings.computeIfPresent(word,(w,ids)->{ids.remove(id);return ids.isEmpty()?null:ids;});
        for(String word:grams(searchable(e))) postings.computeIfAbsent(word,w->ConcurrentHashMap.newKeySet()).add(id);
    }
    private void save(Entry e,boolean revision) {
        try {
            if (db!=null) {
                String json=JSON.writeValueAsString(e);
                synchronized(db) {
                    db.transaction(()->{
                        long now=System.currentTimeMillis();
                        if(revision) db.put("knowledge-history",e.key()+"."+e.version(),json,now);
                        db.put(NS,e.key(),json,now);
                        return null;
                    });
                }
            }
            publish(e);
        } catch(Exception ex) {throw new IllegalStateException("Catalog persistence failed",ex);}
    }

    private static String str(Map<String,Object> q,String name) {
        Object value=q.get(name);
        if (value==null) return "";
        if (!(value instanceof String s) || s.length()>(name.equals("description")?3000:500)
                || s.indexOf(0)>=0) throw new IllegalArgumentException(name);
        return s.strip();
    }
    private static String required(Map<String,Object> q,String name) {
        String s=str(q,name);
        if(s.isEmpty()) throw new IllegalArgumentException(name);
        return s;
    }
    private static int number(Map<String,Object> q,String key,int fallback,int max) {
        Object o=q.get(key);
        if(o==null) return fallback;
        if(!(o instanceof Number n) || n.intValue()!=n.doubleValue() || n.intValue()<0 || n.intValue()>max)
            throw new IllegalArgumentException(key);
        return n.intValue();
    }
    private static boolean filter(Map<String,Object> q,String name,String value) {
        String expected=str(q,name);
        return expected.isEmpty() || expected.equals(value);
    }
    private static boolean matches(Entry e,Map<String,Object> q) {
        return filter(q,"appName",e.appName) && filter(q,"buildId",e.buildId)
                && filter(q,"triggerType",e.triggerType) && filter(q,"environment",e.environment)
                && filter(q,"entryId",e.entryId);
    }
    private static String binding(RequestTrace t) {
        return hash(entryId(t),or(t.getBuildId(),"unknown"));
    }
    private static Map<String,Object> summary(Entry e,int samples) {
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("entryId",e.entryId);
        row.put("appName",e.appName);
        row.put("buildId",e.buildId);
        row.put("environment",e.environment);
        row.put("triggerType",e.triggerType);
        row.put("method",e.method);
        row.put("route",e.route);
        row.put("sources",e.sources);
        row.put("state",e.state());
        row.put("revision",e.version());
        row.put("sampleCount",samples);
        row.put("title",e.knowledge==null?e.route:e.knowledge.title());
        if(e.knowledge!=null) {
            String text=e.knowledge.description();
            row.put("excerpt",text.substring(0,Math.min(140,text.length())));
        }
        return row;
    }
    // Both console views count stable entries. Version-specific descriptions stay separate.
    private Map<String,Object> consoleEntries(List<Hit> hits, Map<String,List<RequestTrace>> samples, Map<String,Object> q) {
        var grouped=new LinkedHashMap<String,List<Entry>>();
        for (Hit hit:hits) grouped.computeIfAbsent(hit.entry.entryId,k->new ArrayList<>()).add(hit.entry);
        int start=Math.min(grouped.size(),number(q,"offset",0,Integer.MAX_VALUE));
        int limit=number(q,"limit",25,100);
        var rows=new ArrayList<Map<String,Object>>();
        boolean node=!str(q,"instanceId").isEmpty();
        for (var versions:grouped.values().stream().skip(start).limit(limit).toList()) {
            var items=new ArrayList<Map<String,Object>>();
            int count=0;
            for (var e:versions) {
                var list=samples.getOrDefault(e.key(),List.of());
                var item=summary(e,list.size());
                item.put("handler",e.handler);
                var families=new TreeSet<String>();
                if (!node) families.addAll(e.families);
                var observed=new ArrayList<Map<String,Object>>();
                for (var t:list) {
                    if (t.getObservedFamilyId()!=null) families.add(t.getObservedFamilyId());
                    if (t.getObservedTypeId()!=null) observed.add(Map.of("type",t.getObservedTypeId(),
                            "id",t.getStoryInstanceId(),"error",t.isHasError() || t.getHttpStatus()>=400,
                            "start",t.getStartTime(),"duration",t.getTotalCostMs(),"status",t.getHttpStatus(),
                            "node",or(t.getInstanceId(),""),"complete",t.isBaselineEligible()));
                }
                item.put("families",families);
                item.put("observed",observed);
                items.add(item);
                count+=list.size();
            }
            rows.add(Map.of("versions",items,"entryId",versions.get(0).entryId,"sampleCount",count));
        }
        return Map.of("items",rows,"total",grouped.size(),"versionCount",hits.size(),"hasMore",start+rows.size()<grouped.size());
    }

    private record Client(String appName, String buildId, String instanceId) {}

    // Header refresh needs no full-text ranking, sample expansion or version sorting.
    private Map<String,Object> consoleSummary(Map<String,Object> q) {
        Set<Client> clients=new LinkedHashSet<>();
        Set<String> ids=new HashSet<>();
        int versionCount=0;
        String node=str(q,"instanceId");
        for (Entry e:bindings.values()) {
            if (e.nodes.isEmpty()) clients.add(new Client(e.appName,e.buildId,null));
            else for (String instance:e.nodes) clients.add(new Client(e.appName,e.buildId,instance));
            if (matches(e,q) && (node.isEmpty() || e.nodes.contains(node))) {
                ids.add(e.entryId);
                versionCount++;
            }
        }
        return Map.of("total",ids.size(),"versionCount",versionCount,"clients",clients);
    }

    private record Hit(Entry entry,int score,String reason) {}

    public Map<String,Object> read(String tool,Map<String,Object> q) {
        if (tool.equals("console_entries") && Integer.valueOf(0).equals(q.get("limit")) && str(q,"query").isEmpty())
            return consoleSummary(q);
        String query=normal(str(q,"query"));
        Set<String> words=grams(query);
        boolean identifier=query.matches("[a-z0-9]+");
        Map<String,Integer> votes=new HashMap<>();
        for(String word:words) for(String id:postings.getOrDefault(word,Set.of())) votes.merge(id,1,Integer::sum);
        var samples=new HashMap<String,List<RequestTrace>>();
        for(var t:traces.get()) if(t.isEvidenceFinalized() && filter(q,"instanceId",t.getInstanceId()))
            samples.computeIfAbsent(binding(t),k->new ArrayList<>()).add(t);
        var hits=new ArrayList<Hit>();
        for(Entry e:bindings.values()) {
            if(!matches(e,q)) continue;
            String node=str(q,"instanceId");
            if (!node.isEmpty() && !e.nodes.contains(node)) continue;
            if(tool.equals("list_knowledge_tasks") && (e.state().equals("CURRENT") ||
                    e.knowledge!=null && e.knowledge.origin().equals("MANUAL"))) continue;
            if(tool.equals("get_catalog")) {
                Object ids=q.get("entryIds");
                if(!(ids instanceof List<?> list) || list.isEmpty() || list.size()>5) throw new IllegalArgumentException();
                if(!list.contains(e.entryId)) continue;
            }
            int n=votes.getOrDefault(e.key(),0);
            boolean exact=!query.isEmpty() && normal(e.method+e.route).equals(query);
            if(!query.isEmpty() && !exact) {
                if (!words.isEmpty() && n==0) continue;
                // An English identifier must be present in full. Shared prefixes are not enough.
                if ((identifier || query.length()==1) && !normal(searchable(e)).contains(query)) continue;
                if (!identifier && words.size()>3 && n<2 && !normal(searchable(e)).contains(query)) continue;
            }
            String reason=exact?"ROUTE":e.knowledge!=null && !query.isEmpty() && normal(e.knowledge.title()).contains(query)?"TITLE":
                    query.isEmpty()?"FILTER":"KEYWORD";
            hits.add(new Hit(e,(exact?10000:reason.equals("TITLE")?5000:0)+n,reason));
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed()
                .thenComparing(h->h.entry.entryId).thenComparing(h->h.entry.buildId));
        if (tool.equals("console_entries")) return consoleEntries(hits,samples,q);
        List<Map<String,Object>> result=new ArrayList<>();
        Set<String> seen=new HashSet<>();
        for(Hit hit:hits) {
            Entry e=hit.entry;
            var list=samples.getOrDefault(e.key(),List.of());
            if(tool.equals("list_builds")) {
                if(!seen.add(hash(e.appName,e.buildId))) continue;
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("appName",e.appName);
                row.put("buildId",e.buildId);
                row.put("gitCommit",e.gitCommit);
                row.put("environment",e.environment);
                row.put("confidence",e.verified()?"COMMIT":e.buildId.contains("+dirty")?"DIRTY":"UNKNOWN");
                String local=str(q,"localCommit");
                row.put("localMatch",!e.verified() || !local.matches("(?i)[0-9a-f]{40,64}") ? "UNKNOWN"
                        : e.gitCommit.equalsIgnoreCase(local) ? "MATCH" : "DIFFERENT");
                result.add(row);
            } else if(tool.equals("list_paths")) {
                for(String path:e.paths) {
                    var matching=list.stream().filter(t->path.equals(t.getCatalogPathId())).toList();
                    if(!str(q,"instanceId").isEmpty() && matching.isEmpty()) continue;
                    result.add(Map.of("entryId",e.entryId,"buildId",e.buildId,"pathId",path,"storyId",ExecutionView.key(e.entryId,path),
                            "origin","OBSERVED","sampleCount",matching.size(),"examples",
                            matching.stream().map(RequestTrace::getStoryInstanceId).filter(Objects::nonNull).limit(3).toList()));
                }
                if(e.knowledge!=null && !e.knowledge.predictedPath().isBlank())
                    result.add(Map.of("entryId",e.entryId,"buildId",e.buildId,"prediction",e.knowledge.predictedPath(),
                            "origin","PREDICTED","sampleCount",0));
            } else {
                var row=summary(e,list.size());
                row.put("match",hit.reason);
                if(tool.equals("get_catalog")) {
                    row.put("knowledge",e.knowledge);
                    row.put("handler",e.handler);
                    row.put("gitCommit",e.gitCommit);
                }
                result.add(row);
            }
        }
        Map<String,Integer> byApp=new TreeMap<>(), byTrigger=new TreeMap<>();
        if(tool.equals("search_catalog")) for(Hit hit:hits) {
            byApp.merge(hit.entry.appName,1,Integer::sum);
            byTrigger.merge(hit.entry.triggerType,1,Integer::sum);
        }
        int max=tool.equals("get_catalog")?5:15;
        int start=Math.min(result.size(),number(q,"offset",0,Integer.MAX_VALUE));
        int limit=number(q,"limit",Math.min(10,max),max);
        if(limit==0) throw new IllegalArgumentException();
        int end=Math.min(result.size(),start+limit);
        return Map.of("items",result.subList(start,end),"total",result.size(),"hasMore",end<result.size(),
                "nextOffset",end,"sampleScope","RETAINED_FINALIZED","facets",
                Map.of("applications",byApp.entrySet().stream().limit(15).toList(),"triggers",byTrigger));
    }

    /** Authenticated console edits are pinned until a person explicitly reopens the entry. */
    public synchronized Map<String,Object> manual(Map<String,Object> q) {
        Entry old=bindings.get(hash(required(q,"entryId"),required(q,"buildId")));
        if(old==null || !old.appName.equals(required(q,"appName"))) throw new IllegalArgumentException();
        if(old.version()!=number(q,"expectedRevision",-1,Integer.MAX_VALUE))
            return Map.of("status","CONFLICT","revision",old.version());
        Entry next=JSON.convertValue(old,Entry.class);
        boolean unlock=Boolean.TRUE.equals(q.get("unlock"));
        if(unlock && (old.knowledge==null || !old.knowledge.origin().equals("MANUAL")))
            throw new IllegalArgumentException();
        String title=unlock?old.knowledge.title():required(q,"title");
        String description=unlock?old.knowledge.description():required(q,"description");
        String keywords=unlock?old.knowledge.keywords():str(q,"keywords");
        next.knowledge=new Revision(old.version()+1,title,description,keywords,"console",
                or(old.sourceHash,""),unlock?"REOPENED":"MANUAL",
                old.knowledge==null?"":old.knowledge.predictedPath(),UUID.randomUUID().toString(),
                hash(title,description,keywords),System.currentTimeMillis());
        next.stale=unlock;
        save(next,true);
        leases.remove(next.key());
        return Map.of("status","SAVED","revision",next.version());
    }

    /** Registration may be called by the authenticated agent only. */
    public void register(String app,String build,String environment,String commit,String trigger,String method,String template,String handler) {
        Entry e=create(app,build,trigger,method,template);
        e.handler=handler;
        e.environment=environment;
        e.gitCommit=commit;
        e.sources.add("REGISTERED");
        merge(e);
    }

    private Entry sync(Map<String,Object> q) {
        String trigger=required(q,"triggerType");
        String route=required(q,"route");
        if(route.contains("?") || route.contains("://")) throw new IllegalArgumentException("Template required");
        if(!trigger.equals("HTTP") && !route.startsWith("/task/")) route="/task/"+route;
        Entry e=create(required(q,"appName"),required(q,"buildId"),trigger,
                "HTTP".equals(trigger)?required(q,"method"):"",route);
        e.handler=or(str(q,"handler"),null);
        e.sourceHash=or(str(q,"fingerprint"),null);
        e.gitCommit=or(str(q,"gitCommit"),null);
        e.environment=or(str(q,"environment"),null);
        e.sources.add("SOURCE");
        return merge(e);
    }

    public synchronized Map<String,Object> write(String tool, Map<String,Object> q, String allowedApp) {
        if(allowedApp.isBlank() || !allowedApp.equals(required(q,"appName"))) throw new IllegalArgumentException();
        if(q.containsKey("storyId") && workbench!=null) return workbench.notes.proposal(tool,q);
        if(tool.equals("sync_entrypoints")) {
            Object input=q.get("entries");
            if(!(input instanceof List<?> entries) || entries.isEmpty() || entries.size()>50)
                throw new IllegalArgumentException("Expected 1-50 entries");
            var ids=new ArrayList<String>();
            for(Object item:entries) {
                if(!(item instanceof Map<?,?> fields)) throw new IllegalArgumentException();
                Map<String,Object> values=new HashMap<>(q);
                fields.forEach((k,v)->values.put(k.toString(),v));
                values.put("appName",allowedApp);
                values.put("buildId",required(q,"buildId"));
                ids.add(sync(values).entryId);
            }
            return Map.of("entryIds",ids);
        }
        String id=required(q,"entryId");
        String key=hash(id,required(q,"buildId"));
        Entry e=bindings.get(key);
        if(e==null || !allowedApp.equals(e.appName)) throw new IllegalArgumentException("Unknown entry");
        long now=System.currentTimeMillis();
        Lease lease=leases.get(key);
        if(tool.equals("get_knowledge_context")) {
            leases.entrySet().removeIf(item->item.getValue().expires<=now);
            if(e.knowledge!=null && e.knowledge.origin().equals("MANUAL"))
                return Map.of("status","LOCKED","revision",e.version());
            if(lease!=null && lease.expires>now && !lease.token.equals(str(q,"lease")))
                return Map.of("status","BUSY","expires",lease.expires);
            Lease fresh=new Lease(UUID.randomUUID().toString(),now+300000);
            leases.put(key,fresh);
            var result=new LinkedHashMap<String,Object>();
            result.put("lease",fresh.token);
            result.put("expires",fresh.expires);
            result.put("entry",e);
            result.put("sampleIds",traces.get().stream().filter(t->t.isEvidenceFinalized() && key.equals(binding(t)))
                    .map(RequestTrace::getStoryInstanceId).filter(Objects::nonNull).limit(3).toList());
            result.put("expectedRevision",e.version());
            result.put("otherBuilds",bindings.values().stream().filter(x->x!=e && x.entryId.equals(id)
                    && x.knowledge!=null).limit(5).map(x->Map.of("buildId",x.buildId,"knowledge",x.knowledge)).toList());
            return result;
        }
        boolean confirm=tool.equals("confirm_knowledge");
        if(!confirm && !tool.equals("update_knowledge")) throw new IllegalArgumentException();
        String request=required(q,"requestId");
        String digest=hash(tool,str(q,"title"),str(q,"description"),str(q,"keywords"),str(q,"source"),
                str(q,"fingerprint"),str(q,"origin"),str(q,"predictedPath"),str(q,"fromBuildId"));
        if(e.knowledge!=null && e.knowledge.requestId().equals(request)) {
            if(!digest.equals(e.knowledge.digest())) throw new IllegalArgumentException("Conflicting retry");
            return Map.of("status","UNCHANGED","revision",e.version());
        }
        if(number(q,"expectedRevision",-1,Integer.MAX_VALUE)!=e.version())
            return Map.of("status","CONFLICT","revision",e.version());
        if(e.knowledge!=null && e.knowledge.origin().equals("MANUAL"))
            return Map.of("status","LOCKED");
        if(lease==null || lease.expires<=now || !lease.token.equals(required(q,"lease")))
            return Map.of("status","LEASE_REQUIRED");

        String fingerprint=required(q,"fingerprint");
        if(e.sourceHash!=null && !e.sourceHash.equals(fingerprint)) return Map.of("status","SOURCE_CHANGED");
        Revision previous=null;
        if(confirm) {
            Entry from=bindings.get(hash(id,required(q,"fromBuildId")));
            if(from==null || from==e || from.knowledge==null || !from.state().equals("CURRENT")
                    || !e.verified() || e.sourceHash==null || !fingerprint.equals(from.knowledge.fingerprint()))
                return Map.of("status","REVIEW_REQUIRED");
            previous=from.knowledge;
        }
        Entry next=JSON.convertValue(e,Entry.class);
        next.knowledge=new Revision(e.version()+1,confirm?previous.title():required(q,"title"),
                confirm?previous.description():required(q,"description"),
                confirm?previous.keywords():str(q,"keywords"),required(q,"source"),fingerprint,
                confirm?"CONFIRMED":"AI",confirm?previous.predictedPath():str(q,"predictedPath"),request,digest,now);
        next.stale=false;
        save(next,true);
        leases.remove(key);
        return Map.of("status","SAVED","revision",next.version(),"state",next.state());
    }
}
