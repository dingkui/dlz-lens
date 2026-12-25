package com.dlz.lens.admin.api;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.workspace.*;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
/**
 * 故事工作区 API 测试：验证受保护流程需要控制台认证、保存证据在清理后仍存活且捕获操作可审查、流式导入在解析前有界。
 */
class StoryWorkspaceApiTest {
    @TempDir Path directory;
    @Test void protectedWorkflowsRequireConsoleAuthentication() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        StoryWorkspaceController api = new StoryWorkspaceController(collector, new LensAdminProperties(), new SavedStoryStore(directory));
        assertEquals(401, api.search(new TraceSearchQuery(), null).getStatusCodeValue());
        assertEquals(401, api.list(null).getStatusCodeValue());
        assertEquals(401, api.save(Collections.singletonMap("storyInstanceId", "missing"), null).getStatusCodeValue());
        assertEquals(401, api.capture(null).getStatusCodeValue());
        assertEquals(401, api.exportCatalog(null).getStatusCodeValue()); collector.stop();
    }
    @Test void savedEvidenceSurvivesClearAndCaptureActionsAreReviewable() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig()); collector.start();
        LensAdminProperties properties = new LensAdminProperties(); properties.setInsecureLocalMode(true);
        StoryWorkspaceController api = new StoryWorkspaceController(collector, properties, new SavedStoryStore(directory));
        collector.getStorage().completeTrace("test-request", "/orders", "GET", 1, 3, 2, 500, "Error", "failed");
        assertThrows(IllegalStateException.class, () -> api.save(Collections.singletonMap("storyInstanceId", "test-request"), null));
        collector.getStoryEngine().observe(collector.getStorage().getTrace("test-request"));
        SavedStory saved = (SavedStory) api.save(Collections.singletonMap("storyInstanceId", "test-request"), null).getBody();
        collector.getStorage().clear();
        assertEquals(200, api.read(saved.getSavedId(), null).getStatusCodeValue());
        assertEquals(200, api.export(saved.getSavedId(), "html", null).getStatusCodeValue());
        assertEquals(true, ((Map<?, ?>) api.capture(null).getBody()).get("enabled"));
        collector.stop();
    }
    @Test void streamedImportsAreBoundedBeforeParsing() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        LensAdminProperties properties = new LensAdminProperties(); properties.setInsecureLocalMode(true);
        StoryWorkspaceController api = new StoryWorkspaceController(collector, properties, new SavedStoryStore(directory));
        MockHttpServletRequest request = new MockHttpServletRequest(); request.setContent(new byte[SavedStoryStore.MAX_BYTES + 1]);
        assertEquals(413, api.importStory(request, null).getStatusCodeValue()); collector.stop();
    }
}
