package com.dlz.lens.admin.api;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.file.Path;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/**
 * 故事工作区 MVC 测试：验证嵌套控制台路径下的搜索绑定与可移植证据输出。
 */
class StoryWorkspaceMvcTest {
    @TempDir Path directory;
    @Test void nestedConsolePathBindsSearchAndProducesPortableEvidence() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        LensAdminProperties properties = new LensAdminProperties(); properties.setInsecureLocalMode(true); properties.setPath("/diagnostics");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new StoryWorkspaceController(collector, properties, new SavedStoryStore(directory)))
                .addPlaceholderValue("dlz.lens.path", "/diagnostics").build();
        collector.getStorage().completeTrace("mvc-request", "/orders", "GET", 10, 20, 10, 500, "Error", "failed");
        collector.getStoryEngine().observe(collector.getStorage().getTrace("mvc-request"));
        mvc.perform(get("/diagnostics/api/traces/search").param("status", "5xx").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.traces[0].storyInstanceId").value("mvc-request"))
                .andExpect(jsonPath("$.traces[0].records").doesNotExist());
        mvc.perform(post("/diagnostics/api/saved-stories").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"storyInstanceId\":\"mvc-request\",\"title\":\"incident\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.schemaVersion").value(1))
                .andExpect(jsonPath("$.instance.evidenceFinalized").value(true));
        mvc.perform(post("/diagnostics/api/saved-stories/import").contentType(MediaType.APPLICATION_JSON).content("invalid-json"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/diagnostics/api/v2/story-catalog/export"))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.schemaVersion").value(1));
        collector.stop();
    }
}
