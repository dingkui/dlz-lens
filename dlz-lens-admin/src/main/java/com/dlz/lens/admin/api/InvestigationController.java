package com.dlz.lens.admin.api;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.security.ConsoleAccessControl;
import com.dlz.lens.admin.workspace.InvestigationReportService;
import com.dlz.lens.admin.workspace.InvestigationService;
import com.dlz.lens.admin.workspace.InvestigationSetupService;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/**
 * 引导式调查 REST 控制器：提供保存故事对比（compare）、预览、SQL 导出、引导式诊断（setup）等接口。
 *
 * <p>复用 Console 会话与同源过滤策略；缺失参数返回 400，未认证 401，不可用 503。</p>
 */
@RestController
@RequestMapping("${dlz.lens.path:/lens}/api/investigation")
public class InvestigationController {
    private final AdminEventProcessor collector;
    private final ConsoleAccessControl access;
    private final InvestigationService investigation;
    private final InvestigationSetupService setup;
    private final InvestigationReportService reports;

    public InvestigationController(AdminEventProcessor collector, LensAdminProperties properties, SavedStoryStore savedStories,
                                   ListableBeanFactory beans) {
        this.collector=collector;
        access = new ConsoleAccessControl(properties); investigation = new InvestigationService(collector, savedStories);
        setup = new InvestigationSetupService(collector, properties, beans); reports = new InvestigationReportService(investigation);
    }

    @GetMapping("/setup")
    public ResponseEntity<?> setup(HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        return ResponseEntity.ok(setup.describe());
    }
    @PostMapping("/compare")
    public ResponseEntity<?> compare(@RequestBody Map<String, String> request, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        return ResponseEntity.ok(investigation.compare(request));
    }
    @GetMapping("/preview")
    public ResponseEntity<?> preview(@RequestParam String storyInstanceId, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text","markdown",StandardCharsets.UTF_8))
                .body(reports.preview(storyInstanceId));
    }

    @GetMapping("/case-sql")
    public ResponseEntity<?> sql(@RequestParam String storyInstanceId, @RequestParam(required=false) String digestId,HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        var trace=com.dlz.lens.admin.workspace.Workbench.exact(collector,storyInstanceId);
        if (trace==null) return missing();
        synchronized (trace) {
            var rows=trace.getRecords().stream()
                    .filter(r->r.getType()!=null && r.getType().isSql())
                    .filter(r->com.dlz.lens.admin.workspace.Workbench.matchesDigest(trace,r,digestId))
                    .map(r->Map.of("eventId", r.getId(), "dataSource", java.util.Objects.toString(r.getDataSourceName(),""),
                            "statement",com.dlz.lens.admin.workspace.CaseSql.retained(r)))
                    .toList();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
        }
    }

    @GetMapping("/report")
    public ResponseEntity<?> report(@RequestParam String savedId, @RequestParam(required = false) String afterSavedId,
                                    HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"lens-investigation.md\"")
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8)).body(reports.report(savedId, afterSavedId));
    }

    @ExceptionHandler(InvestigationService.EvidenceNotFoundException.class)
    public ResponseEntity<?> missing() { return ResponseEntity.notFound().build(); }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        // Errors never echo reference values, driver messages or user supplied metadata.
        return ResponseEntity.badRequest().body(Collections.singletonMap("error", "Invalid investigation references or comparison parameters"));
    }
    @ExceptionHandler(IOException.class)
    public ResponseEntity<?> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Collections.singletonMap("error", "Unable to read saved evidence"));
    }
    private ResponseEntity<?> unauthorized() { return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build(); }
}
