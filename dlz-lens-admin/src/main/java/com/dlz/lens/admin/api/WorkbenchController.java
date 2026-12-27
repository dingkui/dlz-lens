package com.dlz.lens.admin.api;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.EventIngestionService;
import com.dlz.lens.admin.workspace.*;
import com.dlz.lens.admin.ws.SqlWebSocketHandler;
import com.dlz.lens.protocol.transport.CaptureHeartbeat;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@RestController
@RequestMapping("${dlz.lens.path:/lens}/api")
public final class WorkbenchController {
    private final Workbench wb;
    private final LensAdminProperties config;
    private final EventIngestionService ingestion;
    private final ObjectProvider<SqlWebSocketHandler> sockets;
    private final boolean configured;
    public WorkbenchController(Workbench wb,LensAdminProperties config,EventIngestionService ingestion,
                               ObjectProvider<SqlWebSocketHandler> sockets,boolean configured) {
        this.wb=wb;this.config=config;this.ingestion=ingestion;this.sockets=sockets;this.configured=configured;
    }
    @GetMapping("/applications")
    public Object applications(@RequestParam(required=false) Long from, @RequestParam(required=false) Long to,
                               @RequestParam(required=false) String keyword) {
        return wb.applications(from, to, keyword, clientList(null));
    }
    @GetMapping("/applications/interfaces")
    public Object interfaces(@ModelAttribute TraceSearchQuery q) {
        return wb.interfaces(q);
    }
    @GetMapping("/issues")
    public Object issues(@ModelAttribute TraceSearchQuery q,@RequestParam(defaultValue="ALL") String kind) {
        return wb.issues(q,kind);
    }
    @GetMapping("/sql/tables")
    public Object tables(@ModelAttribute TraceSearchQuery q) {return wb.aggregates(q,true,"count",500);}
    @GetMapping("/sql/tables/{id}/executions")
    public Object tableExecutions(@PathVariable String id,@ModelAttribute TraceSearchQuery q,
                                  @RequestHeader(value="X-Lens-Case-Sql",defaultValue="false") boolean include) {
        return wb.tableExecutions(q,id,include);
    }
    @GetMapping("/digests/{id}/executions")
    public Object executions(@ModelAttribute TraceSearchQuery q,@PathVariable String id,
                             @RequestHeader(value="X-Lens-Case-Sql",defaultValue="false") boolean include) {
        return wb.executions(q,id,include);
    }
    @GetMapping("/stories/{id}")
    public Object story(@PathVariable String id,@RequestParam(required=false) String buildId) {
        return wb.story(id,buildId);
    }
    @PostMapping("/stories/{id}/annotations")
    public Object annotate(@PathVariable String id,@RequestBody Map<String,Object> body) {return wb.notes.edit(id,body);}
    @PutMapping("/favorites/{id}")
    public Object favorite(@PathVariable String id){return wb.data.favorite(id,true);}
    @DeleteMapping("/favorites/{id}")
    public Object unpin(@PathVariable String id){return wb.data.favorite(id,false);}
    @PostMapping("/cleanup/preview")
    public Object preview(@RequestBody WorkbenchData.Target target){return wb.data.preview(target);}
    @PostMapping("/cleanup/confirm")
    public Object confirm(@RequestBody Map<String,String> body){return wb.data.confirm(body.get("planId"),body.get("requestId"));}
    @PostMapping("/cleanup/{id}/undo")
    public Object undo(@PathVariable String id){wb.data.undo(id);return Map.of("ok",true);}

    @GetMapping("/clients")
    public Object clients(@RequestParam(required=false) String appName) {
        return Map.of("clients",clientList(appName));
    }
    private List<Map<String,Object>> clientList(String appName) {
        var nodes=ingestion==null?List.<Map<String,Object>>of():ingestion.getPolicies().clients(appName,ingestion.getClientStatuses().snapshot());
        return wb.withExampleClient(nodes,appName);
    }
    @PutMapping("/clients/{id}/capture")
    public Object update(@PathVariable String id,@RequestBody ClientPolicies.Command command) {
        if(ingestion==null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return Map.of("desired",ingestion.getPolicies().change(id,command),"state","PENDING");
    }
    @PostMapping("/ingest/v1/heartbeat")
    public Object heartbeat(@RequestBody CaptureHeartbeat status) {
        if(ingestion==null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        return ingestion.getPolicies().heartbeat(status);
    }
    @GetMapping("/settings/mcp")
    public Object mcp() {
        var current=config.settings().mcp();
        return Map.of("enabled",configured && current.enabled(),"configured",configured,
                "revision",current.revision(),"path",config.getPath().replaceAll("/+$","")+"/mcp");
    }
    public record Switch(Boolean enabled,long expectedRevision){}
    @PutMapping("/settings/mcp")
    public Object toggle(@RequestBody Switch action) {
        if(action.enabled()==null || action.enabled() && !configured) throw new IllegalArgumentException();
        config.settings().toggle(action.enabled(),action.expectedRevision());return mcp();
    }
    @PostMapping("/logout")
    public Object logout(HttpSession session) {
        String id=session.getId();
        session.invalidate();sockets.ifAvailable(s->s.disconnect(id));
        return Map.of("ok",true);
    }
    @PutMapping("/account/password")
    public Object change(@RequestBody Map<String,String> input,HttpSession session) {
        if(!config.isAuthEnabled() || config.isInsecureLocalMode() || !config.isManagedPassword())
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        config.settings().change(config.getPassword(),input.get("currentPassword"),input.get("newPassword"));
        session.invalidate();sockets.ifAvailable(s->s.disconnect(null));return Map.of("ok",true);
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("error","请检查输入、客户端状态或时间范围"));}
}
