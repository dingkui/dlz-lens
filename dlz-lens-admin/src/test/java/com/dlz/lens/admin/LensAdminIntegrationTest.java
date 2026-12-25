package com.dlz.lens.admin;
import com.dlz.lens.admin.persistence.EvidencePersistence;


import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.transport.EventBatch;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.ClassUtils;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "dlz.lens.path=/observatory",
        "dlz.lens.password=admin-test-password",
        "dlz.lens.ingestion-token=agent-test-token",
        "dlz.lens.mcp.read-token=reader-test-token",
        "dlz.lens.mcp.write-token=knowledge-test-token", "dlz.lens.mcp.write-app=catalog-test"
})
/**
 * Admin 端到端集成测试：目录写入与运行时来源合并、MCP 工具初始化与鉴权/来源/协议/体积校验、控制台登录访问与 Agent 事件接收、应用删除需显式认证、畸形报文拒绝、仅拥有服务端运行时与私有控制台存储。
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LensAdminIntegrationTest {
    private static final Path DATABASE = temporaryDatabase();
    private final ObjectMapper mapper = new ObjectMapper();

    @LocalServerPort
    private int port;
    @Autowired
    private ApplicationContext context;
    @Autowired
    private LensAdminProperties properties;
    @Autowired
    private AdminEventProcessor collector;
    @Autowired
    private EvidencePersistence persistence;

    @Test
    void catalogWriterIsScopedAndRuntimeJoinsSourceAndMappings() throws Exception {
        String base="/observatory/mcp";
        assertThat(post(browser(),base+"/knowledge","{}","reader-test-token").statusCode()).isEqualTo(401);
        assertThat(post(browser(),base,"{}","knowledge-test-token").statusCode()).isEqualTo(401);
        assertThat(get(browser(),"/observatory/api/catalog").statusCode()).isEqualTo(401);
        var writer = io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport.builder(uri("").toString())
                .endpoint(base+"/knowledge").customizeRequest(b -> b.header("Authorization","Bearer knowledge-test-token")).build();
        var reader = io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport.builder(uri("").toString())
                .endpoint(base).customizeRequest(b -> b.header("Authorization","Bearer reader-test-token")).build();
        try(var w=io.modelcontextprotocol.client.McpClient.sync(writer).build();
            var r=io.modelcontextprotocol.client.McpClient.sync(reader).build()) {
            w.initialize();
            r.initialize();
            var context=new java.util.HashMap<String,Object>();
            context.put("appName","catalog-test");
            context.put("buildId","test-build");
            var sync=new java.util.HashMap<>(context);
            sync.put("entries",java.util.List.of(java.util.Map.of("triggerType","HTTP","method","POST","route","/catalog/orders/{id}")));
            var forbidden=new java.util.HashMap<>(sync);
            forbidden.put("appName","outside");
            assertThat(w.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest("sync_entrypoints",forbidden)).isError()).isTrue();
            String id=call(w,"sync_entrypoints",sync).path("entryIds").get(0).asText();
            context.put("entryId",id);
            var claim=call(w,"get_knowledge_context",context);
            var update=new java.util.HashMap<>(context);
            update.put("lease",claim.path("lease").asText());
            update.put("expectedRevision",0);
            update.put("title","保存订单");
            update.put("description","校验明细后保存订单");
            update.put("source","OrderController.java#save");
            update.put("fingerprint","source-v1");
            update.put("requestId","operation-1");
            assertThat(call(w,"update_knowledge",update).path("status").asText()).isEqualTo("SAVED");
            assertThat(call(w,"update_knowledge",update).path("status").asText()).isEqualTo("UNCHANGED");
            var query=java.util.Map.<String,Object>of("query","保存订单","appName","catalog-test");
            assertThat(call(r,"search_catalog",query).at("/items/0/sampleCount").asInt(-1)).isZero();
            String registration=mapper.writeValueAsString(java.util.Map.of("appName","catalog-test","buildId","test-build",
                    "entries",java.util.List.of(java.util.Map.of("method","POST","route","/catalog/orders/{id}","handler","Orders#save"))));
            assertThat(post(browser(),"/observatory/api/ingest/v1/entries",registration,"reader-test-token").statusCode()).isEqualTo(401);
            assertThat(post(browser(),"/observatory/api/ingest/v1/entries",registration,"agent-test-token").statusCode()).isEqualTo(200);
            EventBatch b=new EventBatch();
            b.setAppName("catalog-test");
            b.setBuildIdentity(com.dlz.lens.admin.config.BuildIdentities.detect("catalog-test","test"));
            b.getBuildIdentity().setBuildId("test-build");
            b.setBatchSequence(1); b.setInstanceId("test"); b.setBootId("catalog-test");
            var completion=new com.dlz.lens.protocol.transport.TraceCompletion();
            completion.setStoryInstanceId("catalog-example"); completion.setTraceId("catalog-example");
            completion.setRouteTemplate("/catalog/orders/{id}"); completion.setRequestMethod("POST");
            completion.setRequestUrl("/catalog/orders/123"); completion.setHttpStatus(500);
            completion.setStartTime(System.currentTimeMillis()-5); completion.setEndTime(System.currentTimeMillis());
            b.getCompletions().add(completion);
            assertThat(post(browser(),"/observatory/api/ingest/v1/events",mapper.writeValueAsString(b),"agent-test-token").statusCode()).isEqualTo(200);
            for(int i=0;i<100 && (collector.getStorage().getTrace("catalog-example")==null ||
                    !collector.getStorage().getTrace("catalog-example").isEvidenceFinalized());i++) Thread.sleep(25);
            var results=call(r,"search_catalog",query);
            assertThat(results.path("total").asInt()).isOne();
            assertThat(results.at("/items/0/sources").size()).isEqualTo(3);
            assertThat(results.at("/items/0/sampleCount").asInt()).isOne();
            var restored=new com.dlz.lens.admin.workspace.BusinessCatalog(collector,persistence.getDatabase());
            assertThat(restored.read("search_catalog",query)).containsEntry("total",1);
            String path=call(r,"list_paths",context).at("/items/0/pathId").asText();
            assertThat(path).isNotEmpty();
            context.put("pathId",path);
            context.put("representative",true);
            assertThat(call(r,"search_requests",context).at("/traces/0/storyInstanceId").asText()).isEqualTo("catalog-example");
            assertThat(call(r,"get_request_evidence",java.util.Map.of("requestId","catalog-example")).toString()).contains("catalog-example");
        }
    }

    private JsonNode call(io.modelcontextprotocol.client.McpSyncClient client,String tool,java.util.Map<String,Object> args) {
        var result=client.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest(tool,args));
        assertThat(result.isError()).as(tool+" "+result.content()).isFalse();
        return mapper.valueToTree(result.structuredContent());
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("dlz.lens.storage.mode",()->"split");
        registry.add("dlz.lens.storage.main.path",DATABASE::toString);
        registry.add("dlz.lens.storage.events.path",()->DATABASE.resolveSibling("events.db").toString());
        registry.add("dlz.lens.file-queue-path",()->DATABASE.resolveSibling("inbox").toString());
        registry.add("dlz.lens.storage.path", DATABASE::toString);
        registry.add("dlz.lens.story-store-path", DATABASE::toString);
    }

    @Test
    void standardMcpClientInitializesAndCallsAllFourReadOnlyTools() throws Exception {
        var transport = io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport.builder(uri("").toString())
                .endpoint("/observatory/mcp").customizeRequest(b -> b.header("Authorization", "Bearer reader-test-token")).build();
        try (var client = io.modelcontextprotocol.client.McpClient.sync(transport)
                .requestTimeout(java.time.Duration.ofSeconds(10)).build()) {
            var initialized = client.initialize(); // SDK also sends notifications/initialized.
            assertThat(initialized.protocolVersion()).isIn("2025-03-26", "2025-06-18");
            assertThat(client.listTools().tools()).extracting(io.modelcontextprotocol.spec.McpSchema.Tool::name)
                    .containsExactlyInAnyOrder("check_connection", "search_requests", "get_request_evidence", "compare_requests",
                            "search_catalog","get_catalog","list_builds","list_paths","list_knowledge_tasks");
            for (String name : java.util.List.of("check_connection", "search_requests"))
                assertThat(client.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest(name, java.util.Map.of())).isError()).isFalse();
            for (String name : java.util.List.of("get_request_evidence", "compare_requests")) {
                var args = name.equals("get_request_evidence") ? java.util.Map.<String,Object>of("requestId", "not-retained")
                        : java.util.Map.<String,Object>of("beforeRequestId", "not-retained", "afterRequestId", "not-retained");
                var missing = client.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest(name,args));
                assertThat(missing.isError()).isTrue(); assertThat(missing.content().toString()).contains("NOT_FOUND");
            }
            var filtered = client.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest(
                    "search_requests", java.util.Map.of("finding", "BUSINESS_FAILURE", "keyword", "orders",
                    "minDurationMs", 100, "maxDurationMs", 3000)));
            assertThat(filtered.isError()).isNotEqualTo(true);
            var invalid = client.callTool(new io.modelcontextprotocol.spec.McpSchema.CallToolRequest("search_requests", java.util.Map.of("limit",51)));
            assertThat(invalid.isError()).isTrue(); assertThat(invalid.content().toString()).contains("INVALID_ARGUMENT");
        }
    }

    @Test
    void mcpEnforcesSeparateCredentialsOriginProtocolAndBodyLimit() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        for (String token : java.util.List.of("wrong", "agent-test-token"))
            assertThat(post(browser(),"/observatory/mcp",body,token).statusCode()).isEqualTo(401);
        assertThat(post(browser(),"/observatory/mcp",body,null).statusCode()).isEqualTo(401);
        var request = HttpRequest.newBuilder(uri("/observatory/mcp")).header("Authorization","Bearer reader-test-token")
                .header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        assertThat(browser().send(request.copy().header("Origin","https://attacker.invalid").build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        assertThat(browser().send(request.copy().header("MCP-Protocol-Version","1900-01-01").build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
        assertThat(browser().send(request.copy().POST(HttpRequest.BodyPublishers.ofString(" ".repeat(32769))).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(413);
    }

    @Test
    void rootOpensConfiguredConsoleAndRequiresLogin() throws Exception {
        HttpClient browser = browser();
        HttpResponse<String> home = get(browser, "/");
        assertThat(home.statusCode()).isEqualTo(302);
        assertThat(home.headers().firstValue("Location")).isPresent();
        URI redirect = uri("/").resolve(home.headers().firstValue("Location").orElseThrow());
        assertThat(redirect).isEqualTo(uri("/observatory/"));
        HttpResponse<String> page = get(browser, "/observatory/");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("<html");
        JsonNode auth = mapper.readTree(get(browser, "/observatory/api/auth-status").body());
        assertThat(auth.path("authRequired").asBoolean()).isTrue();
        assertThat(auth.path("authenticated").asBoolean()).isFalse();
        assertThat(auth.path("insecureLocalMode").asBoolean()).isFalse();
        assertThat(get(browser, "/observatory/api/stats").statusCode()).isEqualTo(401);
    }

    @Test
    void receivesStarterEventsWithAgentTokenAndReadsThemAfterBrowserLogin() throws Exception {
        HttpClient browser = browser();
        String id = "remote-admin-" + UUID.randomUUID();
        EventBatch batch = new EventBatch();
        batch.setAppName("order-service");
        batch.setBuildIdentity(com.dlz.lens.admin.config.BuildIdentities.detect("order-service", "test-build"));
        batch.setBatchSequence(7);batch.setBootId("test-boot");batch.setInstanceId("test-instance");
        SqlRecord record = new SqlRecord();
        record.setId(id);
        record.setType(ExecuteType.SELECT);
        record.setOperationType("SELECT");
        record.setSql("select product_name from product where id = ?");
        batch.getEvents().add(record);
        String payload = mapper.writeValueAsString(batch);

        assertThat(post(browser, "/observatory/api/ingest/v1/events", payload, null).statusCode()).isEqualTo(401);
        assertThat(post(browser, "/observatory/api/ingest/v1/events", payload, "wrong-token").statusCode()).isEqualTo(401);
        HttpResponse<String> accepted = post(browser, "/observatory/api/ingest/v1/events", payload, "agent-test-token");
        assertThat(accepted.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(accepted.body()).path("acceptedCount").asInt()).isEqualTo(1);
        JsonNode duplicate = mapper.readTree(post(browser, "/observatory/api/ingest/v1/events", payload, "agent-test-token").body());
        assertThat(duplicate.path("duplicateCount").asInt()).isEqualTo(1);

        long deadline = System.nanoTime() + 5_000_000_000L;
        while (collector.getStorage().getById(id) == null && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertThat(collector.getStorage().getById(id)).isNotNull();
        assertThat(persistence.getDatabase().get("events", id)).isNull();
        assertThat(persistence.getDatabase().split().recoveryKeys(10)).isNotEmpty();
        assertThat(post(browser, "/observatory/api/login", "{\"username\":\"lens\",\"password\":\"incorrect\"}", null)
                .statusCode()).isEqualTo(401);
        assertThat(post(browser, "/observatory/api/login", "{\"username\":\"lens\",\"password\":\"admin-test-password\"}", null)
                .statusCode()).isEqualTo(200);
        HttpResponse<String> received = get(browser, "/observatory/api/records/" + id);
        assertThat(received.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(received.body()).path("appName").asText()).isEqualTo("order-service");
        assertThat(mapper.readTree(received.body()).path("instanceId").asText()).isEqualTo("test-instance");
        String scope = "?appName=order-service&instanceId=test-instance";
        assertThat(mapper.readTree(get(browser, "/observatory/api/records"+scope).body()).path("total").asInt()).isPositive();
        assertThat(mapper.readTree(get(browser, "/observatory/api/digests"+scope).body()).path("digests").size()).isPositive();
        assertThat(mapper.readTree(get(browser, "/observatory/api/stats?instanceId=no-match").body()).path("totalRecords").asInt()).isZero();
        assertThat(mapper.readTree(get(browser, "/observatory/api/digests?instanceId=no-match").body()).path("digests").size()).isZero();
        assertThat(get(browser, "/observatory/api/catalog?view=entries&limit=0").statusCode()).isEqualTo(200);
        JsonNode diagnostics = mapper.readTree(get(browser, "/observatory/api/stats").body()).path("consoleStorage");
        assertThat(diagnostics.path("storage").asText()).isEqualTo("dlz-db");
        assertThat(diagnostics.path("dialect").asText()).isEqualTo("sqlite");
        assertThat(diagnostics.path("writeFailures").asInt()).isZero();
    }

    @Test
    void deletionOfEntriesRequiresAnAuthenticatedExplicitApplication() throws Exception {
        var browser=browser();
        String clear="/observatory/api/clear";
        assertThat(post(browser,clear+"?appName=cleanup-test&deleteEntries=true","{}",null).statusCode()).isEqualTo(401);
        assertThat(post(browser,"/observatory/api/login","{\"username\":\"lens\",\"password\":\"admin-test-password\"}",null)
                .statusCode()).isEqualTo(200);
        var catalog=context.getBean(com.dlz.lens.admin.workspace.BusinessCatalog.class);
        catalog.register("cleanup-test","v1","test",null,"HTTP","POST","/cleanup","Test");
        var query=java.util.Map.<String,Object>of("appName","cleanup-test","limit",0);
        assertThat(post(browser,clear+"?deleteEntries=true","{}",null).statusCode()).isEqualTo(400);
        assertThat(post(browser,clear+"?appName=cleanup-test","{}",null).statusCode()).isEqualTo(200);
        assertThat(catalog.read("console_entries",query).get("total")).isEqualTo(1);
        assertThat(post(browser,clear+"?appName=cleanup-test&deleteEntries=true","{}",null).statusCode()).isEqualTo(200);
        assertThat(catalog.read("console_entries",query).get("total")).isEqualTo(0);
    }

    @Test
    void rejectsMalformedPayloadEvenWithValidAgentToken() throws Exception {
        assertThat(post(browser(), "/observatory/api/ingest/v1/events", "{malformed", "agent-test-token")
                .statusCode()).isEqualTo(400);
    }

    @Test
    void ownsOnlyServerRuntimeAndPrivateConsoleStorage() {
        assertThat(properties.isConsoleEnabled()).isTrue();
        assertThat(properties.isIngestionEnabled()).isTrue();
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        assertThat(context.getBeansOfType(AdminEventProcessor.class)).hasSize(1).containsKey("dlzServerIngestionCollector");
        assertThat(context.containsBean("dlzWebTraceFilter")).isFalse();
        assertThat(ClassUtils.isPresent("com.dlz.lens.starter.config.LensClientAutoConfiguration", context.getClassLoader())).isFalse();
        assertThat(ClassUtils.isPresent("com.dlz.lens.starter.web.WebTraceFilter", context.getClassLoader())).isFalse();
        assertThat(ClassUtils.isPresent("com.dlz.lens.starter.web.DataSourceBeanPostProcessor", context.getClassLoader())).isFalse();
        assertThat(Files.isRegularFile(DATABASE)).isTrue();
        assertThat(persistence.diagnostics()).containsEntry("storage", "dlz-db").containsEntry("dialect", "sqlite");
    }

    private HttpResponse<String> get(HttpClient client, String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient client, String path, String body, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private static Path temporaryDatabase() {
        try {
            return Files.createTempDirectory("lens-admin-test-").resolve("lens-console.db");
        } catch (IOException failure) {
            throw new IllegalStateException("Could not create isolated Admin test database", failure);
        }
    }
}
