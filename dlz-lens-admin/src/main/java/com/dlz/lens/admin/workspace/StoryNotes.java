package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.persistence.EvidenceDatabase;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static com.dlz.lens.admin.workspace.ExecutionView.*;

/** Human edits are authoritative. The separate knowledge channel can only submit proposals. */
public final class StoryNotes {
    public record Note(String storyId,String stepId,int revision,Map<String,String> content,String source,
                       boolean locked,Map<String,String> suggestion,String suggestionId,String requestId,long updatedAt) {}
    private record Lease(String id,long expires,int revision,String build) {}
    private final Workbench wb;
    private final WorkbenchStore store,history;
    private final Map<String,Note> notes;
    private final Map<String,Lease> leases=new HashMap<>();
    StoryNotes(Workbench wb,EvidenceDatabase db) {
        this.wb=wb;
        store=new WorkbenchStore(db,"notes"); history=new WorkbenchStore(db,"history");
        notes=new ConcurrentHashMap<>(store.all(Note.class));
    }
    Note get(String story,String step) {
        return notes.getOrDefault(key(story,step),new Note(story,step,0,Map.of(),"",false,Map.of(),"","",0));
    }
    long pendingCount(String story) {
        return notes.values().stream().filter(n->story.equals(n.storyId()) && !n.suggestionId().isEmpty()).count();
    }
    String title(String story) {return story.isEmpty()?"":get(story,"").content().getOrDefault("title","");}
    // Example text is virtual. Persisted edits always take precedence on restart.
    void example(String story,String step,Map<String,String> content) {
        notes.putIfAbsent(key(story,step),new Note(story,step,0,content,"demo",false,Map.of(),"","",0));
    }
    private Note check(String story,String step,String build,Map<String,Object> input) {
        var path=wb.story(story,build);
        if(!Workbench.match(text(input.get("appName")),text(path.get("appName"))) || !Workbench.match(text(input.get("entryId")),text(path.get("entryId"))))
            throw new IllegalArgumentException();
        if(!step.isBlank() && ((List<?>)path.get("steps")).stream().noneMatch(s->step.equals(((Map<?,?>)s).get("stepId"))))
            throw new IllegalArgumentException();
        return get(story,step);
    }
    private static Map<String,String> content(Map<?,?> raw,boolean step) {
        Map<String,String> result=new LinkedHashMap<>();
        for(String field:step?List.of("label","why"):List.of("title","when","result","tip")) {
            String value=text(raw.get(field)).trim();
            if(value.length()>3000) throw new IllegalArgumentException();
            result.put(field,value);
        }
        if(result.get(step?"label":"title").isBlank()) throw new IllegalArgumentException();
        return result;
    }
    private Note save(Note note) {
        String id=key(note.storyId(),note.stepId());
        history.put(id+"."+note.revision(),note);
        store.put(id,note);
        notes.put(id,note); leases.remove(id);
        return note;
    }
    public synchronized Note edit(String id,Map<String,Object> input) {
        String step=text(input.get("stepId")),action=text(input.get("action")),request=text(input.get("requestId"));
        if("STEP".equals(input.get("target")) && step.isBlank()) throw new IllegalArgumentException();
        var old=check(id,step,null,input);
        if(!request.isBlank() && request.equals(old.requestId())) return old;
        if(!Integer.toString(old.revision()).equals(text(input.get("expectedRevision")))) throw new ResponseStatusException(HttpStatus.CONFLICT);
        boolean lock=old.locked();
        var current=old.content();
        String source=old.source();
        var suggestion=old.suggestion();
        String pending=old.suggestionId();
        switch(action) {
            case "SAVE" -> {
                if(!(input.get("content") instanceof Map<?,?> fields)) throw new IllegalArgumentException();
                current=content(fields,!step.isEmpty()); source="manual"; lock=!Boolean.FALSE.equals(input.get("locked"));
                pending=""; suggestion=Map.of();
            }
            case "LOCK","UNLOCK" -> lock=action.equals("LOCK");
            case "ACCEPT","IGNORE" -> {
                if(pending.isEmpty() || !pending.equals(input.get("suggestionId"))) throw new ResponseStatusException(HttpStatus.CONFLICT);
                if(action.equals("ACCEPT")) {
                    if(lock) throw new ResponseStatusException(HttpStatus.CONFLICT);
                    source="accepted"; current=suggestion;
                }
                pending=""; suggestion=Map.of();
            }
            default -> throw new IllegalArgumentException();
        }
        return save(new Note(id,step,old.revision()+1,current,source,lock,suggestion,pending,request,System.currentTimeMillis()));
    }
    synchronized Map<String,Object> proposal(String tool,Map<String,Object> q) {
        String story=text(q.get("storyId")),step=text(q.get("stepId")),build=text(q.get("buildId"));
        if(build.isBlank() || story.isBlank() || text(q.get("appName")).isBlank()) throw new IllegalArgumentException();
        Note old=check(story,step,build,q);
        String id=key(story,step),request=text(q.get("requestId"));
        if(!request.isBlank() && request.equals(old.requestId())) return Map.of("status","PENDING","revision",old.revision());
        if(old.locked()) return Map.of("status","LOCKED","revision",old.revision());
        if(tool.equals("get_knowledge_context")) {
            var lease=new Lease(UUID.randomUUID().toString(),System.currentTimeMillis()+300000,old.revision(),build);
            leases.put(id,lease);
            return Map.of("lease",lease.id(),"expectedRevision",old.revision(),"current",old.content(),"story",wb.story(story,build));
        }
        Lease lease=leases.get(id);
        if(!tool.equals("update_knowledge") || request.isBlank() || lease==null || lease.expires()<System.currentTimeMillis()
                || !lease.build().equals(build) || !lease.id().equals(q.get("lease")) || lease.revision()!=old.revision()
                || !Integer.toString(old.revision()).equals(text(q.get("expectedRevision")))) return Map.of("status","CONFLICT");
        var proposal=step.isEmpty()?content(Map.of("title",q.get("title"),"when",text(q.get("when")),
                "result",q.get("description"),"tip",text(q.get("tip"))),false):
                content(Map.of("label",q.get("title"),"why",q.get("description")),true);
        var note=save(new Note(story,step,old.revision()+1,old.content(),old.source(),false,proposal,
                UUID.randomUUID().toString(),request,System.currentTimeMillis()));
        return Map.of("status","PENDING","revision",note.revision());
    }
    synchronized void remove(String story) {
        for(var n:List.copyOf(notes.values())) if(n.storyId().equals(story)) {
            String id=key(story,n.stepId());
            for(int i=1;i<=n.revision();i++) history.remove(id+"."+i);
            store.remove(id); notes.remove(id); leases.remove(id);
        }
    }
}
