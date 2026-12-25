package com.dlz.lens.admin.server;
import com.dlz.lens.admin.web.AdminWebConfiguration;


import com.dlz.lens.admin.api.InvestigationController;
import com.dlz.lens.admin.api.StoryWorkspaceController;
import com.dlz.lens.admin.workspace.SavedStory;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import java.util.HashMap;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 调查共享存储测试：验证自动配置把同一内存存储注入保存、重开与调查控制器。
 */
class InvestigationSharedStoreTest {
    @Test void autoConfigurationInjectsOneMemoryStoreIntoSaveReopenAndInvestigationControllers() {
        new WebApplicationContextRunner().withConfiguration(AutoConfigurations.of(AdminWebConfiguration.class))
                .withPropertyValues("dlz.lens.insecure-local-mode=true", "dlz.lens.storage.enabled=false", "dlz.lens.websocket-enabled=false")
                .withBean(AdminEventProcessor.class, () -> new AdminEventProcessor(new AdminProcessingConfig())).run(context -> {
                    assertThat(context).hasNotFailed(); assertThat(context).hasSingleBean(SavedStoryStore.class);
                    AdminEventProcessor collector = context.getBean(AdminEventProcessor.class);
                    try {
                        collector.getStorage().completeTrace("baseline", "/orders", "GET", 10, 20, 10, 200, null, null);
                        collector.getStorage().getTrace("baseline").setEvidenceFinalized(true);
                        Map<String, String> save = new HashMap<>(); save.put("storyInstanceId", "baseline"); save.put("title", "before");
                        StoryWorkspaceController workspace = context.getBean(StoryWorkspaceController.class);
                        SavedStory saved = (SavedStory) workspace.save(save, null).getBody();
                        collector.clear();
                        assertThat(context.getBean(SavedStoryStore.class).read(saved.getSavedId())).isNotNull();
                        assertThat(workspace.read(saved.getSavedId(), null).getStatusCodeValue()).isEqualTo(200);
                        collector.getStorage().completeTrace("after", "/orders", "GET", 30, 40, 10, 200, null, null);
                        collector.getStorage().getTrace("after").setEvidenceFinalized(true);
                        save.put("storyInstanceId", "after");
                        SavedStory after = (SavedStory) workspace.save(save, null).getBody();
                        Map<String, String> request = new HashMap<>(); request.put("beforeSavedId", saved.getSavedId()); request.put("afterSavedId", after.getSavedId());
                        Map<?, ?> comparison = (Map<?, ?>) context.getBean(InvestigationController.class).compare(request, null).getBody();
                        assertThat(comparison.get("status")).isEqualTo("OBSERVATION_ONLY");
                    } finally { collector.stop(); }
                });
    }
}
