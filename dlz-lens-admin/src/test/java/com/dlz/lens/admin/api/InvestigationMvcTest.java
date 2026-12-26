package com.dlz.lens.admin.api;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.security.ConsoleAccessControl;
import com.dlz.lens.admin.security.ConsoleSecurityFilter;
import com.dlz.lens.admin.workspace.SavedStory;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.model.RequestTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 调查 MVC 测试：验证案例 SQL 导出需认证、按类型区分且与可分享证据隔离；setup/compare/report 受会话与跨源 POST 保护；工作区保存与重开共用同一存储且坏引用处理安全。
 */
class InvestigationMvcTest {
    @Test void caseExportIsAuthenticatedTypedAndSeparateFromShareableEvidence() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        collector.start();
        try {
            LensAdminProperties props=new LensAdminProperties();
            props.setUsername("developer"); props.setPassword("private");
            SavedStoryStore store=new SavedStoryStore();
            MockMvc mvc=mvc(collector,props,store);
            var r=new com.dlz.lens.admin.model.SqlRecord();
            r.setId("evt"); r.setStoryInstanceId("onsite"); r.setTraceId("onsite");
            r.setType(com.dlz.lens.protocol.model.ExecuteType.SELECT);
            r.setSql("select '?' as label, ?, ?, ? /* ? */");
            r.setParameters(List.of(new com.dlz.lens.protocol.model.SqlParameter("O'Brien","String"),
                    new com.dlz.lens.protocol.model.SqlParameter("42","Integer"),
                    new com.dlz.lens.protocol.model.SqlParameter(null,"null")));
            collector.collect(r);
            collector.getStorage().completeTrace("onsite","/orders","GET",10,20,10,200,null,null);
            var trace=collector.getStorage().getTrace("onsite");
            trace.setEvidenceFinalized(true);
            String path="/diagnostics/api/investigation/";
            for (String action:List.of("case-sql","preview"))
                mvc.perform(get(path+action).param("storyInstanceId","onsite")).andExpect(status().isUnauthorized());
            mvc.perform(get(path+"case-sql").session(session()).param("storyInstanceId","onsite"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$[0].statement.sql").value("select '?' as label, 'O''Brien', 42, NULL /* ? */"));
            var timeline = MockMvcBuilders.standaloneSetup(
                    new ConsoleController(collector.getStorage(), props, null, collector))
                    .addPlaceholderValue("dlz.lens.path", "/diagnostics").addFilters(new ConsoleSecurityFilter(props)).build();
            String detailPath = "/diagnostics/api/v2/story-instances/onsite";
            timeline.perform(get(detailPath).header("X-Lens-Case-Sql", "true")).andExpect(status().isUnauthorized());
            timeline.perform(get(detailPath).session(session())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.caseSql").doesNotExist());
            timeline.perform(get(detailPath).session(session()).header("X-Lens-Case-Sql", "true"))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                    .andExpect(jsonPath("$.caseSql.evt.sql").value("select '?' as label, 'O''Brien', 42, NULL /* ? */"))
                    .andExpect(jsonPath("$.instance.records[0].caseSql").doesNotExist());
            var response=mvc.perform(get(path+"preview").session(session()).param("storyInstanceId","onsite"))
                .andExpect(status().isOk()).andReturn().getResponse();
            org.assertj.core.api.Assertions.assertThat(response.getContentAsString()).contains("onsite").doesNotContain("Brien");
            org.assertj.core.api.Assertions.assertThat(new ObjectMapper().writeValueAsString(trace)).doesNotContain("Brien");
            org.assertj.core.api.Assertions.assertThat(store.listSummaries()).isEmpty();
            org.assertj.core.api.Assertions.assertThat(com.dlz.lens.admin.workspace.CaseSql.capture(r).sql()).isNull();
            r.setSql("select ?, ?");
            r.setParameters(List.of(new com.dlz.lens.protocol.model.SqlParameter("42","Integer")));
            org.assertj.core.api.Assertions.assertThat(com.dlz.lens.admin.workspace.CaseSql.capture(r).sql()).isNull();
        } finally { collector.stop(); }
    }

    @Test void protectsSetupComparisonAndReportBySessionAndRejectsCrossOriginPost() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        try {
            LensAdminProperties properties = new LensAdminProperties(); properties.setUsername("developer"); properties.setPassword("private");
            SavedStoryStore store = new SavedStoryStore(); SavedStory saved = store.save(trace("before"), new BuildIdentity(), "baseline");
            MockMvc mvc = mvc(collector, properties, store); MockHttpSession session = session();
            mvc.perform(get("/diagnostics/api/investigation/setup")).andExpect(status().isUnauthorized());
            mvc.perform(post("/diagnostics/api/investigation/compare").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get("/diagnostics/api/investigation/report").param("savedId", saved.getSavedId())).andExpect(status().isUnauthorized());
            mvc.perform(post("/diagnostics/api/investigation/compare").session(session).header("Origin", "https://attacker.example")
                    .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("cross-site request rejected"));
            mvc.perform(get("/diagnostics/api/investigation/setup").session(session)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.checks[0].key").value("capture")).andExpect(jsonPath("$.checks[0].state").value("DISABLED"));
            mvc.perform(get("/diagnostics/api/investigation/report").session(session).param("savedId", saved.getSavedId()))
                    .andExpect(status().isOk()).andExpect(content().contentType("text/markdown;charset=UTF-8"))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"lens-investigation.md\""));
        } finally { collector.stop(); }
    }

    @Test void workspaceSaveAndReopenUseTheSameStoreForComparisonAndBadReferencesAreSafe() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        try {
            LensAdminProperties properties = new LensAdminProperties(); properties.setInsecureLocalMode(true);
            SavedStoryStore store = new SavedStoryStore(); MockMvc mvc = mvc(collector, properties, store);
            collector.getStorage().completeTrace("before", "/products", "GET", 10, 20, 10, 200, null, null);
            collector.getStorage().getTrace("before").setEvidenceFinalized(true);
            String created = mvc.perform(post("/diagnostics/api/saved-stories").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"storyInstanceId\":\"before\",\"title\":\"baseline\"}"))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            String id = new ObjectMapper().readTree(created).path("savedId").asText();
            collector.clear();
            mvc.perform(get("/diagnostics/api/saved-stories/" + id)).andExpect(status().isOk());
            Map<String, String> body = new HashMap<>(); body.put("beforeSavedId", id); body.put("afterSavedId", id);
            mvc.perform(post("/diagnostics/api/investigation/compare").contentType(MediaType.APPLICATION_JSON).content(new ObjectMapper().writeValueAsBytes(body)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_COMPARABLE"))
                    .andExpect(jsonPath("$.canCompare").value(false))
                    .andExpect(jsonPath("$.metrics[2].key").value("sqlCount"));
            mvc.perform(get("/diagnostics/api/investigation/report").param("savedId", "../../private/credentials"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Invalid investigation references or comparison parameters"));
            mvc.perform(get("/diagnostics/api/investigation/report").param("savedId", UUID.randomUUID().toString())).andExpect(status().isNotFound());
            mvc.perform(post("/diagnostics/api/investigation/compare").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"beforeSavedId\":\"" + id + "\",\"afterSavedId\":\"" + id + "\",\"afterStoryInstanceId\":\"before\"}"))
                    .andExpect(status().isBadRequest());
        } finally { collector.stop(); }
    }

    private MockMvc mvc(AdminEventProcessor collector, LensAdminProperties properties, SavedStoryStore store) {
        properties.setPath("/diagnostics");
        return MockMvcBuilders.standaloneSetup(new InvestigationController(collector, properties, store, null),
                        new StoryWorkspaceController(collector, properties, store))
                .addPlaceholderValue("dlz.lens.path", "/diagnostics").addFilters(new ConsoleSecurityFilter(properties)).build();
    }
    private MockHttpSession session() { MockHttpSession session = new MockHttpSession(); session.setAttribute(ConsoleAccessControl.SESSION_AUTH_KEY, true); return session; }
    private RequestTrace trace(String id) { RequestTrace trace = new RequestTrace(id); trace.setRequestMethod("GET"); trace.setRequestUrl("/products");
        trace.setStartTime(10); trace.complete(20, 10, 200, null, null); trace.setEvidenceFinalized(true); return trace; }
}
