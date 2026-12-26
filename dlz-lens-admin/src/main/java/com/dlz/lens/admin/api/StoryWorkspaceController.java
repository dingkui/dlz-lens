package com.dlz.lens.admin.api;

import com.dlz.lens.admin.analysis.*;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.security.ConsoleAccessControl;
import com.dlz.lens.admin.workspace.*;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 故事工作区 REST 控制器：提供请求证据搜索、保存/导入/读取/删除故事、捕获现场、验收及导出目录等接口。
 *
 * <p>出入参均做隐私与长度控制；参数非法、JSON 无效、状态冲突、存储不可用和未认证分别返回对应 HTTP 状态。</p>
 */
@RestController
@RequestMapping("${dlz.lens.path:/lens}/api")
public class StoryWorkspaceController {
    private final AdminEventProcessor collector;
    private final ConsoleAccessControl access;
    private final SavedStoryStore savedStories;
    private final TraceSearchService search;
    public StoryWorkspaceController(AdminEventProcessor collector, LensAdminProperties properties, SavedStoryStore savedStories) {
        this.collector = collector; this.access = new ConsoleAccessControl(properties);
        this.savedStories = savedStories; this.search = new TraceSearchService(collector.getStorage(),
                collector.getStoryEngine().getCompiler(), collector.getStoryEngine().getBuildIdentity());
    }
    @GetMapping("/traces/search")
    public ResponseEntity<?> search(@ModelAttribute TraceSearchQuery query, HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        if (collector.getWorkbench()!=null) return ResponseEntity.ok(collector.getWorkbench().search(query));
        return ResponseEntity.ok(new EvidenceQueryService(collector).search(query));
    }
    public ResponseEntity<?> list(HttpSession session) throws IOException { return list(Map.of(),session); }

    @GetMapping("/saved-stories")
    public ResponseEntity<?> list(@RequestParam Map<String,String> params, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        List<Map<String, Object>> summaries = savedStories.listSummaries().stream()
                .filter(row -> List.of("appName","buildId","instanceId").stream().allMatch(key ->
                        !params.containsKey(key) || params.get(key).isBlank() || params.get(key).equals(row.get(key))))
                .toList();
        Map<String, Object> result = new LinkedHashMap<>(); result.put("savedStories", summaries);
        result.put("capacity", SavedStoryStore.MAX_SAVED); result.put("maxBytes", SavedStoryStore.MAX_BYTES);
        return ResponseEntity.ok(result);
    }
    @PostMapping("/saved-stories")
    public ResponseEntity<?> save(@RequestBody Map<String, String> body, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        RequestTrace trace = com.dlz.lens.admin.workspace.Workbench.exact(collector,body.get("storyInstanceId"));
        if (trace == null) return ResponseEntity.notFound().build();
        if (!trace.isEvidenceFinalized()) throw new IllegalStateException("Request evidence is still being collected; retry after finalization");
        BuildIdentity build = TraceEvidenceSupport.buildFor(trace, collector.getStoryEngine().getBuildIdentity());
        return ResponseEntity.status(HttpStatus.CREATED).body(savedStories.save(trace, build, body.get("title")));
    }
    @PostMapping(value = "/saved-stories/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> importStory(HttpServletRequest request, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        if (request.getContentLengthLong() > SavedStoryStore.MAX_BYTES)
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Collections.singletonMap("error", "Snapshot exceeds 2 MiB"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
        int read;
        while ((read = request.getInputStream().read(buffer)) != -1) {
            if (bytes.size() + read > SavedStoryStore.MAX_BYTES)
                return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Collections.singletonMap("error", "Snapshot exceeds 2 MiB"));
            bytes.write(buffer, 0, read);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(savedStories.importJson(bytes.toByteArray()));
    }
    @GetMapping("/saved-stories/{id}")
    public ResponseEntity<?> read(@PathVariable String id, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        SavedStory saved = savedStories.read(id);
        if (saved == null) return ResponseEntity.notFound().build();
        Map<String, Object> result = new LinkedHashMap<>(); result.put("saved", saved);
        result.put("instance", saved.getInstance()); result.put("baselineEligible", saved.getInstance().isBaselineEligible());
        result.put("compiledStory", collector.getStoryEngine().getCompiler().compile(saved.getInstance(),
                saved.getBuild() == null ? collector.getStoryEngine().getBuildIdentity() : saved.getBuild()));
        return ResponseEntity.ok(result);
    }
    @GetMapping("/saved-stories/{id}/export")
    public ResponseEntity<?> export(@PathVariable String id, @RequestParam(defaultValue = "json") String format,
                                    HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        SavedStory saved = savedStories.read(id); if (saved == null) return ResponseEntity.notFound().build();
        if (!"json".equals(format) && !"html".equals(format)) throw new IllegalArgumentException("format must be json or html");
        boolean html = "html".equals(format);
        byte[] bytes = html ? savedStories.exportHtml(saved).getBytes(StandardCharsets.UTF_8) : savedStories.exportJson(saved);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"lens-story-" + id + "." + format + "\"")
                .contentType(html ? new MediaType("text", "html", StandardCharsets.UTF_8) : MediaType.APPLICATION_JSON).body(bytes);
    }
    @DeleteMapping("/saved-stories/{id}")
    public ResponseEntity<?> delete(@PathVariable String id, HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        return savedStories.delete(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
    @GetMapping("/capture")
    public ResponseEntity<?> capture(HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        Map<String, Object> status = collector.getCaptureStatus();
        status.put("running", collector.isStarted());
        status.put("enabled", collector.isStarted() && Boolean.TRUE.equals(status.get("enabled")));
        return ResponseEntity.ok(status);
    }

    @PostMapping("/v2/story-acceptance")
    public ResponseEntity<?> accept(@RequestBody StoryAcceptanceRequest request, HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        return ResponseEntity.ok(new StoryAcceptanceService().evaluate(collector.getStoryEngine().getCatalog(), request));
    }
    @GetMapping("/v2/story-catalog/export")
    public ResponseEntity<?> exportCatalog(HttpSession session) throws IOException {
        if (!access.isAuthenticated(session)) return unauthorized();
        StoryCatalog catalog = collector.getStoryEngine().getCatalog();
        byte[] json;
        synchronized (catalog) { json = new ObjectMapper().writeValueAsBytes(catalog.snapshot()); }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"lens-catalog.json\"")
                .contentType(MediaType.APPLICATION_JSON).body(json);
    }
    @GetMapping("/v2/business-routes")
    public ResponseEntity<?> routes(@RequestParam(required = false) String familyId,
                                    @RequestParam(required = false) String buildId,
                                    @RequestParam(defaultValue = "json") String format, HttpSession session) {
        if (!access.isAuthenticated(session)) return unauthorized();
        BusinessRouteService service = new BusinessRouteService();
        BusinessRouteReport report = service.describe(collector.getStoryEngine().getCatalog(), familyId, buildId);
        if ("json".equals(format)) return ResponseEntity.ok(report);
        if (!"markdown".equals(format)) throw new IllegalArgumentException("format must be json or markdown");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"lens-business-routes.md\"")
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8)).body(service.toMarkdown(report));
    }
    private Number number(Map<String, Object> body, String key, Number fallback) {
        Object value = body.getOrDefault(key, fallback);
        if (!(value instanceof Number)) throw new IllegalArgumentException(key + " must be numeric");
        return (Number) value;
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Collections.singletonMap("error", error.getMessage()));
    }
    @ExceptionHandler(JsonProcessingException.class)
    public ResponseEntity<?> invalidJson(JsonProcessingException error) {
        return ResponseEntity.badRequest().body(Collections.singletonMap("error", "Invalid Lens snapshot JSON"));
    }
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> stateConflict(IllegalStateException error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Collections.singletonMap("error", error.getMessage()));
    }
    @ExceptionHandler(IOException.class)
    public ResponseEntity<?> unavailable(IOException error) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Collections.singletonMap("error", "Unable to read/write the saved evidence store"));
    }
    private ResponseEntity<?> unauthorized() { return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build(); }
}
