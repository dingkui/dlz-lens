package com.dlz.lens.admin.workspace;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.admin.model.*;
import com.dlz.lens.admin.model.RequestTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;
/**
 * 保存故事存储测试：验证保存分离且脱敏的证据并在进程重启后可重开、导入时重新应用策略且 HTML 导出不能执行证据文本（防 XSS）。
 */
class SavedStoryStoreTest {
    @TempDir Path directory;
    @Test void savesDetachedSanitizedEvidenceAndReopensAfterProcessRestart() throws Exception {
        SavedStoryStore store = new SavedStoryStore(directory);
        RequestTrace trace = trace();
        SavedStory saved = store.save(trace, new BuildIdentity(), "database incident");
        String json = new String(store.exportJson(saved), StandardCharsets.UTF_8);
        assertFalse(json.contains("alice-secret")); assertFalse(json.contains("sql-secret")); assertFalse(json.contains("param-secret"));
        assertFalse(json.contains("login-secret"));
        assertTrue(trace.getRecords().get(0).getSql().contains("sql-secret"), "saving must not mutate the live instance");
        SavedStory reopened = new SavedStoryStore(directory).read(saved.getSavedId());
        assertEquals("request-1", reopened.getInstance().getStoryInstanceId());
        assertEquals(1, reopened.getInstance().getRecords().size());
        assertEquals(500, reopened.getInstance().getHttpStatus());
        assertEquals(1, store.list().size());
        assertTrue(store.delete(saved.getSavedId())); assertNull(store.read(saved.getSavedId()));
    }
    @Test void importsReapplyPolicyAndHtmlExportCannotExecuteEvidenceText() throws Exception {
        SavedStory incoming = new SavedStory(); incoming.setInstance(trace()); incoming.setTitle("<script>alert(1)</script>");
        SavedStoryStore store = new SavedStoryStore(directory);
        SavedStory saved = store.importJson(new ObjectMapper().writeValueAsBytes(incoming));
        String html = store.exportHtml(saved);
        assertFalse(html.contains("<script>")); assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("sql-secret"));
        assertThrows(IllegalArgumentException.class, () -> store.read("../../outside"));
        assertThrows(IllegalArgumentException.class, () -> store.importJson(new byte[SavedStoryStore.MAX_BYTES + 1]));
        incoming.setSchemaVersion(99);
        assertThrows(IllegalArgumentException.class, () -> store.importJson(new ObjectMapper().writeValueAsBytes(incoming)));
    }
    private RequestTrace trace() {
        RequestTrace trace = new RequestTrace("request-1"); trace.setRequestMethod("GET");
        trace.setRequestUrl("/orders?customer=alice-secret"); trace.setStartTime(10);
        SqlRecord record = new SqlRecord(); record.setType(ExecuteType.SELECT); record.setOperationType("SELECT");
        record.setSql("select * from accounts where password='sql-secret'"); record.setCostMs(12);
        record.setErrorMessage("password=login-secret"); record.setSuccess(false);
        trace.addRecord(record); trace.complete(100, 90, 500, "SQLException", "password=login-secret");
        return trace;
    }
}
