package com.dlz.lens.admin.api;

import com.dlz.lens.admin.workspace.BusinessCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务目录 REST 控制器：提供业务入口/版本的分页搜索、说明编辑与解锁、应用入口登记（POST entries）等接口；访问受 Console 登录会话与同源策略保护。
 */
@RestController
@RequestMapping("${dlz.lens.path:/lens}/api")
public final class BusinessCatalogController {
    private final BusinessCatalog catalog;
    private final ObjectMapper json = new ObjectMapper();

    public BusinessCatalogController(BusinessCatalog catalog) { this.catalog = catalog; }

    @GetMapping("/catalog")
    public ResponseEntity<?> search(@RequestParam Map<String,String> params) {
        try {
            Map<String,Object> q=new HashMap<>(params);
            for(String key:List.of("limit","offset")) if(params.containsKey(key))
                q.put(key,Integer.parseInt(params.get(key)));
            String mode=params.getOrDefault("view","search");
            if(mode.equals("stories") && catalog.workbench()!=null)
                return ResponseEntity.ok(catalog.workbench().stories(params.get("appName"),params.get("entryId"),params.get("buildId"),null));
            if(mode.equals("detail")) q.put("entryIds",List.of(params.getOrDefault("entryId","")));
            String tool=switch(mode) {
                case "entries" -> "console_entries";
                case "detail" -> "get_catalog";
                case "paths" -> "list_paths";
                case "builds" -> "list_builds";
                default -> "search_catalog";
            };
            return ResponseEntity.ok(catalog.read(tool,q));
        } catch(IllegalArgumentException invalid) { return ResponseEntity.badRequest().build(); }
    }

    @PostMapping(value="/catalog/description", consumes="application/json")
    public ResponseEntity<?> edit(@RequestBody Map<String,Object> input, jakarta.servlet.http.HttpSession session) {
        if(!Boolean.TRUE.equals(session.getAttribute(
                com.dlz.lens.admin.security.ConsoleAccessControl.SESSION_AUTH_KEY)))
            return ResponseEntity.status(403).build();
        try { return ResponseEntity.ok(catalog.manual(input)); }
        catch(IllegalArgumentException invalid) { return ResponseEntity.badRequest().build(); }
    }

    public record Mapping(String method,String route,String handler,com.dlz.lens.protocol.model.TriggerType triggerType) {}
    public record Registration(String appName,String buildId,String environment,String gitCommit,List<Mapping> entries) {}

    @PostMapping("/ingest/v1/entries")
    public ResponseEntity<?> register(HttpServletRequest request) throws java.io.IOException {
        byte[] data=request.getInputStream().readNBytes(131073);
        if(data.length>131072) return ResponseEntity.status(413).build();
        Registration r;
        try { r=json.readValue(data,Registration.class); }
        catch(java.io.IOException invalid) { return ResponseEntity.badRequest().build(); }
        if(r==null || (r.environment()!=null && !valid(r.environment())) || (r.gitCommit()!=null && !valid(r.gitCommit())) || !valid(r.appName()) || !valid(r.buildId()) || r.entries()==null || r.entries().size()>100
                || r.entries().stream().anyMatch(e->e==null || !valid(e.method()) || !valid(e.route())
                || e.route().contains("?") || !valid(e.handler()))) return ResponseEntity.badRequest().build();
        for(Mapping e:r.entries())
            catalog.register(r.appName(),r.buildId(),r.environment(),r.gitCommit(),e.triggerType()==null?"HTTP":e.triggerType().name(),e.method(),e.route(),e.handler());
        return ResponseEntity.ok(Map.of("registered",r.entries().size()));
    }

    private boolean valid(String s) { return s!=null && !s.isBlank() && s.length()<=500; }
}
