package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.admin.persistence.EvidenceDatabase;
import com.dlz.lens.admin.security.DefaultLensSanitizer;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 已保存故事存储：原子写入、有界的 JSON 文件存储。
 *
 * <p>关键规则：保存、导入、导出始终应用保守导出策略；校验保存 ID 防路径穿越；导出支持 JSON 与 HTML；对外摘要/列表有界；异常处理保证不暴露原始敏感内容。</p>
 */
public class SavedStoryStore {
    public static final int MAX_SAVED = 100;
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private final Path directory;
    private final EvidenceDatabase database;
    private final Map<String, String> memory;
    private final int retentionDays;
    private static final String NAMESPACE = "saved-evidence";
    private final ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final DefaultLensSanitizer sanitizer = new DefaultLensSanitizer(new AdminProcessingConfig());
    public SavedStoryStore(Path directory) {
        this.directory = directory.toAbsolutePath().normalize(); this.database = null;
        this.memory = null; this.retentionDays = 90;
    }
    public SavedStoryStore(EvidenceDatabase database, int retentionDays) {
        this.directory = null; this.database = Objects.requireNonNull(database);
        this.memory = null; this.retentionDays = retentionDays;
    }
    /** Used when persistent storage is explicitly disabled. */
    public SavedStoryStore() {
        this.directory = null; this.database = null; this.memory = new LinkedHashMap<>(); this.retentionDays = 0;
    }

    public synchronized SavedStory save(RequestTrace trace, BuildIdentity build, String title) throws IOException {
        if (trace == null || trace.getStoryInstanceId() == null) throw new IllegalArgumentException("A story instance is required");
        SavedStory saved = new SavedStory();
        saved.setInstance(trace); saved.setBuild(build); saved.setTitle(title);
        return persist(saved);
    }
    public synchronized SavedStory importJson(byte[] json) throws IOException {
        if (json == null || json.length > MAX_BYTES) throw new IllegalArgumentException("Snapshot exceeds 2 MiB");
        SavedStory incoming = mapper.readValue(json, SavedStory.class);
        if (incoming.getSchemaVersion() != 1 || incoming.getInstance() == null
                || incoming.getInstance().getStoryInstanceId() == null)
            throw new IllegalArgumentException("Unsupported snapshot schema or missing instance");
        return persist(incoming);
    }
    private SavedStory persist(SavedStory source) throws IOException {
        SavedStory saved = sanitized(source);
        saved.setSavedId(UUID.randomUUID().toString()); saved.setSavedAt(System.currentTimeMillis());
        byte[] bytes = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(saved);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Snapshot exceeds 2 MiB");
        if (database != null) {
            database.put(NAMESPACE, saved.getSavedId(), new String(bytes, StandardCharsets.UTF_8), saved.getSavedAt());
            database.retain(NAMESPACE, MAX_SAVED, retentionDays);
            return saved;
        }
        if (memory != null) {
            memory.put(saved.getSavedId(), new String(bytes, StandardCharsets.UTF_8));
            while (memory.size() > MAX_SAVED) memory.remove(memory.keySet().iterator().next());
            return saved;
        }
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "snapshot-", ".tmp");
        try {
            Files.write(temporary, bytes);
            try { Files.move(temporary, path(saved.getSavedId()), StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, path(saved.getSavedId())); }
        } finally { Files.deleteIfExists(temporary); }
        List<Map<String, Object>> all = listSummaries();
        for (int i = MAX_SAVED; i < all.size(); i++) Files.deleteIfExists(path((String) all.get(i).get("savedId")));
        return saved;
    }
    private static Map<String, Object> summary(SavedStory saved) {
        RequestTrace t = saved.getInstance();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("appName", t.getAppName()); item.put("instanceId", t.getInstanceId());
        item.put("savedId", saved.getSavedId()); item.put("title", saved.getTitle()); item.put("savedAt", saved.getSavedAt());
        item.put("storyInstanceId", t.getStoryInstanceId()); item.put("buildId", t.getBuildId());
        item.put("triggerType", t.getTriggerType().name()); item.put("routeTemplate", t.getRouteTemplate());
        item.put("requestUrl", t.getRequestUrl()); item.put("requestMethod", t.getRequestMethod());
        if ("HTTP".equals(t.getTriggerType().name())) item.put("httpStatus", t.getHttpStatus());
        item.put("totalCostMs", t.getTotalCostMs()); item.put("completeness", t.getCompleteness());
        return item;
    }

    /** Reads one snapshot at a time; the list never retains all event graphs in memory. */
    public synchronized List<Map<String, Object>> listSummaries() throws IOException {
        if (directory == null) {
            List<Map<String, Object>> result = new ArrayList<>();
            for (String id : storedIds()) {
                SavedStory saved = read(id); if (saved == null) continue;
                result.add(summary(saved));
            }
            result.sort(Comparator.<Map<String, Object>>comparingLong(item -> (Long) item.get("savedAt")).reversed()
                    .thenComparing(item -> (String) item.get("savedId")));
            return result;
        }
        if (!Files.isDirectory(directory)) return Collections.emptyList();
        List<Map<String, Object>> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.json")).collect(Collectors.toList())) {
                try {
                    SavedStory saved = read(file.getFileName().toString().replace(".json", ""));
                    if (saved == null) continue;
                    result.add(summary(saved));
                } catch (IOException | IllegalArgumentException invalid) { /* Invalid external files are not evidence. */ }
            }
        }
        result.sort(Comparator.<Map<String, Object>>comparingLong(item -> (Long) item.get("savedAt")).reversed()
                .thenComparing(item -> (String) item.get("savedId")));
        return result;
    }
    public synchronized List<SavedStory> list() throws IOException {
        if (directory == null) {
            List<SavedStory> result = new ArrayList<>();
            for (String id : storedIds()) { SavedStory saved = read(id); if (saved != null) result.add(saved); }
            result.sort(Comparator.comparingLong(SavedStory::getSavedAt).reversed().thenComparing(SavedStory::getSavedId));
            return result;
        }
        if (!Files.isDirectory(directory)) return Collections.emptyList();
        List<SavedStory> result = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.json"))
                    .collect(Collectors.toList())) {
                try {
                    SavedStory saved = read(file.getFileName().toString().replace(".json", ""));
                    if (saved != null) result.add(saved);
                } catch (IOException | IllegalArgumentException invalid) {
                    // A partially copied or corrupt external file is not promoted to evidence.
                }
            }
        }
        result.sort(Comparator.comparingLong(SavedStory::getSavedAt).reversed()
                .thenComparing(SavedStory::getSavedId));
        return result;
    }
    public synchronized SavedStory read(String id) throws IOException {
        validateId(id);
        if (directory == null) {
            String json = database == null ? memory.get(id) : database.get(NAMESPACE, id);
            if (json == null) return null;
            if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IOException("Snapshot exceeds 2 MiB");
            SavedStory saved = mapper.readValue(json, SavedStory.class);
            if (saved.getSchemaVersion() != 1 || saved.getInstance() == null) throw new IOException("Invalid snapshot");
            saved = sanitized(saved); saved.setSavedId(id); return saved;
        }
        Path file = path(id);
        if (!Files.exists(file)) return null;
        if (Files.size(file) > MAX_BYTES) throw new IOException("Snapshot exceeds 2 MiB");
        SavedStory saved = mapper.readValue(Files.readAllBytes(file), SavedStory.class);
        if (saved.getSchemaVersion() != 1 || saved.getInstance() == null) throw new IOException("Invalid snapshot");
        saved = sanitized(saved); saved.setSavedId(id);
        return saved;
    }
    public synchronized boolean delete(String id) throws IOException {
        validateId(id);
        if (database != null) return database.delete(NAMESPACE, id);
        if (memory != null) return memory.remove(id) != null;
        return Files.deleteIfExists(path(id));
    }
    private List<String> storedIds() {
        if (database != null) return database.list(NAMESPACE, MAX_SAVED).stream()
                .map(EvidenceDatabase.Document::getId).collect(Collectors.toList());
        return new ArrayList<>(memory.keySet());
    }
    public byte[] exportJson(SavedStory saved) throws IOException {
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(sanitized(saved));
    }
    public String exportHtml(SavedStory saved) throws IOException {
        SavedStory safe = sanitized(saved); RequestTrace t = safe.getInstance();
        StringBuilder html = new StringBuilder("<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">");
        html.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>Lens 故障证据</title><style>body{font:14px system-ui;max-width:1100px;margin:32px auto;padding:0 20px;color:#18212f}table{width:100%;border-collapse:collapse}td,th{padding:8px;border:1px solid #ddd;text-align:left}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#f5f7fa;padding:16px}small{color:#566}</style>")
                .append("<h1>").append(escape(safe.getTitle())).append("</h1><p>")
                .append(escape(t.getRequestMethod() == null ? t.getTriggerType().name() : t.getRequestMethod())).append(' ').append(escape(t.getRouteTemplate() == null ? t.getRequestUrl() : t.getRouteTemplate()))
                .append("HTTP".equals(t.getTriggerType().name()) ? " · HTTP " + t.getHttpStatus() : "").append(" · ").append(t.getTotalCostMs()).append("ms · ")
                .append(escape(String.valueOf(t.getCompleteness()))).append("</p><p>Build: ")
                .append(escape(t.getBuildId())).append("</p><small>脱敏快照；未观察到的事件不代表没有发生。耗时可能重叠，不能直接相加。</small>")
                .append("<table><thead><tr><th>序号</th><th>事件</th><th>耗时</th><th>调用者</th><th>证据</th></tr></thead><tbody>");
        for (SqlRecord r : t.getRecords()) {
            html.append("<tr><td>").append(r.getSeqInTrace()).append("</td><td>").append(escape(r.getSql()))
                    .append("</td><td>").append(r.getCostMs()).append("ms</td><td>");
            if (r.getCaller() != null) html.append(escape(r.getCaller().getClassName())).append('.').append(escape(r.getCaller().getMethodName()))
                    .append(':').append(r.getCaller().getLineNumber());
            html.append("</td><td>").append(escape(r.getErrorMessage())).append(" ").append(escape(String.valueOf(r.getTags()))).append("</td></tr>");
        }
        html.append("</tbody></table><details><summary>完整脱敏证据（包括异常链和源码）</summary><pre>")
                .append(escape(new String(exportJson(safe), StandardCharsets.UTF_8))).append("</pre></details></html>");
        return html.toString();
    }
    private SavedStory sanitized(SavedStory source) throws IOException {
        // Serialization makes a detached snapshot; the live collector records are never changed.
        SavedStory safe = mapper.readValue(mapper.writeValueAsBytes(source), SavedStory.class);
        RequestTrace t = safe.getInstance();
        if (t == null || t.getRecords().size() > 1000) throw new IllegalArgumentException("Invalid or oversized instance");
        t.setRequestUrl(sanitizer.sanitizeRequestUrl(t.getRequestUrl()));
        t.setRouteTemplate(sanitizer.sanitizeRequestUrl(t.getRouteTemplate()));
        t.setRequestErrorMessage(sanitizer.sanitizeErrorMessage(t.getRequestErrorMessage()));
        SqlRecord requestFailure = new SqlRecord();
        requestFailure.setExceptionDetails(t.getRequestExceptionDetails());
        requestFailure.setExceptionTruncated(t.isRequestExceptionTruncated());
        sanitizer.sanitize(requestFailure);
        t.setRequestExceptionDetails(requestFailure.getExceptionDetails());
        t.setRequestExceptionTruncated(requestFailure.isExceptionTruncated());
        for (SqlRecord r : t.getRecords()) {
            if (r.getParameters() != null && r.getParameters().contains(null))
                throw new IllegalArgumentException("Parameters cannot contain null entries");
            if (r.getSourceAnchors() != null) r.getSourceAnchors().setAnchors(r.getSourceAnchors().getAnchors()
                    .stream().filter(Objects::nonNull).collect(Collectors.toList()));
            sanitizer.sanitize(r);
        }
        safe.setTitle(sanitizer.sanitizeErrorMessage(source.getTitle() == null || source.getTitle().trim().isEmpty()
                ? (t.getRequestMethod() == null ? t.getTriggerType().name() : t.getRequestMethod()) + " " + (t.getRouteTemplate() == null ? t.getRequestUrl() : t.getRouteTemplate()) : source.getTitle()));
        // Apply credential/URL redaction to every metadata string, including imported caller and labels.
        JsonNode tree = redactTree(mapper.valueToTree(safe), 0);
        return mapper.treeToValue(tree, SavedStory.class);
    }
    private JsonNode redactTree(JsonNode node, int depth) {
        if (depth > 24) throw new IllegalArgumentException("Snapshot nesting exceeds limit");
        if (node.isTextual()) return TextNode.valueOf(sanitizer.sanitizeMetadata(node.asText(), 4000));
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            List<String> names = new ArrayList<>(); object.fieldNames().forEachRemaining(names::add);
            for (String name : names) object.set(name, redactTree(object.get(name), depth + 1));
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) array.set(i, redactTree(array.get(i), depth + 1));
        }
        return node;
    }
    private Path path(String id) {
        validateId(id);
        return directory.resolve(id + ".json");
    }
    private void validateId(String id) {
        if (id == null || !id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
            throw new IllegalArgumentException("Invalid saved-story id");
    }
    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
