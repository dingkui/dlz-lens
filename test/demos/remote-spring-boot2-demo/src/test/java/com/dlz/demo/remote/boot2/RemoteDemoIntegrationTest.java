package com.dlz.demo.remote.boot2;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** A standalone business consumer actually sends its real JDBC evidence over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RemoteDemoIntegrationTest {
    private static final String TOKEN = "remote-demo-integration-test-token";
    private static final String DATA_DIRECTORY = Paths.get("target", "remote-test",
            UUID.randomUUID().toString()).toAbsolutePath().toString().replace('\\', '/');
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<JsonNode> BATCHES = new CopyOnWriteArrayList<>();
    private static final AtomicReference<Throwable> RECEIVER_ERROR = new AtomicReference<>();
    private static final HttpServer RECEIVER = receiver();

    @DynamicPropertySource
    static void remoteReceiver(DynamicPropertyRegistry registry) {
        // The test receiver URL is registered after the Starter's environment post-processor.
        registry.add("dlz.lens.enabled", () -> true);
        registry.add("dlz.lens.build-version", () -> "remote-boot2-v1");
        registry.add("dlz.lens.server-url", () ->
                "http://127.0.0.1:" + RECEIVER.getAddress().getPort());
        registry.add("dlz.lens.token", () -> TOKEN);
        registry.add("dlz.lens.spool-enabled", () -> true);
        registry.add("dlz.lens.spool-path", () -> DATA_DIRECTORY + "/boot2-spool");
    }

    @Autowired private TestRestTemplate http;

    @AfterAll
    static void stopReceiver() {
        RECEIVER.stop(0);
    }

    @Test
    void keepsTheBusinessApplicationFreeOfConsoleAndStorageRuntime() {
        assertThat(classPresent("javax.servlet.Filter")).isTrue();
        assertThat(classPresent("jakarta.servlet.Filter")).isFalse();
        assertThat(classPresent("com.dlz.lens.admin.web.AdminWebConfiguration")).isFalse();
        assertThat(classPresent("com.dlz.lens.admin.ingestion.EventIngestionController")).isFalse();
        assertThat(classPresent("com.dlz.db.DB")).isFalse();
        assertThat(classPresent("org.sqlite.JDBC")).isFalse();
        assertThat(http.getForEntity("/lens/", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/lens/api/auth-status", String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void pushesRealSqlAndCompletionWithTheConfiguredIdentity() throws Exception {
        ResponseEntity<JsonNode> response = http.getForEntity("/api/products", JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().size()).isEqualTo(2);
        assertThat(response.getHeaders().getFirst("X-Trace-Id")).isNotBlank();
        String storyId = storyId(response);
        List<JsonNode> events = eventsAfterCompletion(storyId);
        assertThat(events).anySatisfy(event -> {
            assertThat(event.path("sql").asText()).contains("demo_product");
            assertThat(event.path("success").asBoolean()).isTrue();
        });
        assertThat(BATCHES).anySatisfy(batch -> {
            assertThat(batch.path("appName").asText()).isEqualTo("lens-remote-boot2-demo");
            assertThat(batch.path("buildIdentity").path("version").asText())
                    .isEqualTo("remote-boot2-v1");
            assertThat(batch.path("schemaVersion").asInt()).isEqualTo(2);
        });
    }

    @Test
    void pushesRepeatedReadsAndFailedSqlWithoutChangingBusinessResponses() throws Exception {
        ResponseEntity<JsonNode> repeated = http.getForEntity("/api/products/repeated-reads", JsonNode.class);
        assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(repeated.getBody().size()).isEqualTo(6);
        List<JsonNode> events = eventsAfterCompletion(storyId(repeated));
        assertThat(events.stream().filter(event -> event.path("sql").asText().contains("demo_product")).count())
                .isEqualTo(6);
        ResponseEntity<JsonNode> failed = http.getForEntity("/api/errors/sql", JsonNode.class);
        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(eventsAfterCompletion(storyId(failed))).anySatisfy(event -> {
            assertThat(event.path("sql").asText()).contains("demo_missing_table");
            assertThat(event.path("success").asBoolean()).isFalse();
            assertThat(event.path("errorType").asText()).isNotBlank();
        });
    }

    @Test
    void commitsAndRollsBackBusinessTransactionsAndPushesTheirBoundaries() throws Exception {
        int before = stock();
        ResponseEntity<JsonNode> committed = http.postForEntity("/api/products/1/reserve", null, JsonNode.class);
        assertThat(committed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(stock()).isEqualTo(before - 1);
        assertOperation(eventsAfterCompletion(storyId(committed)), "BEGIN");
        assertOperation(eventsAfterCompletion(storyId(committed)), "COMMIT");

        int beforeFailure = stock();
        ResponseEntity<JsonNode> rolledBack = http.postForEntity(
                "/api/products/1/reserve?fail=true", null, JsonNode.class);
        assertThat(rolledBack.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(stock()).isEqualTo(beforeFailure);
        assertOperation(eventsAfterCompletion(storyId(rolledBack)), "UPDATE");
        assertOperation(eventsAfterCompletion(storyId(rolledBack)), "ROLLBACK");
    }

    private int stock() {
        return http.getForObject("/api/products/1", JsonNode.class).path("stock").asInt();
    }

    private String storyId(ResponseEntity<JsonNode> response) {
        String id = response.getHeaders().getFirst("X-DLZ-Story-Id");
        assertThat(id).isNotBlank();
        return id;
    }

    private void assertOperation(List<JsonNode> events, String operation) {
        assertThat(events).anySatisfy(event -> assertThat(event.path("operationType").asText())
                .isEqualTo(operation));
    }

    private List<JsonNode> eventsAfterCompletion(String storyId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            List<JsonNode> events = new ArrayList<>();
            boolean completed = false;
            for (JsonNode batch : BATCHES) {
                for (JsonNode event : batch.path("events")) {
                    if (storyId.equals(event.path("storyInstanceId").asText())) events.add(event);
                }
                for (JsonNode completion : batch.path("completions")) {
                    if (storyId.equals(completion.path("storyInstanceId").asText())) completed = true;
                }
            }
            assertThat(RECEIVER_ERROR.get()).as("HTTP receiver should accept the actual compressed batch").isNull();
            if (completed) return events;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No remote completion for story " + storyId);
    }

    private static HttpServer receiver() {
        try {
            HttpServer receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            receiver.createContext("/lens/api/ingest/v1/events", exchange -> {
                try {
                    assertThat(exchange.getRequestMethod()).isEqualTo("POST");
                    assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer " + TOKEN);
                    assertThat(exchange.getRequestHeaders().getFirst("Content-Encoding")).isEqualTo("gzip");
                    JsonNode acceptedBatch;
                    try (InputStream input = new GZIPInputStream(exchange.getRequestBody());
                         ByteArrayOutputStream body = new ByteArrayOutputStream()) {
                        byte[] buffer = new byte[4096];
                        int size;
                        while ((size = input.read(buffer)) != -1) body.write(buffer, 0, size);
                        acceptedBatch=JSON.readTree(body.toByteArray()); BATCHES.add(acceptedBatch);
                    }
                    byte[] ack=JSON.createObjectNode().put("bootId",acceptedBatch.path("bootId").asText()).put("batchSequence",acceptedBatch.path("batchSequence").asLong()).put("durable",true).put("acceptedCount",acceptedBatch.path("events").size()+acceptedBatch.path("completions").size()).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,ack.length);exchange.getResponseBody().write(ack);
                } catch (Throwable error) {
                    RECEIVER_ERROR.compareAndSet(null, error);
                    exchange.sendResponseHeaders(500, -1);
                } finally {
                    exchange.close();
                }
            });
            receiver.start();
            return receiver;
        } catch (Exception error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    private static boolean classPresent(String name) {
        try {
            Class.forName(name, false, RemoteDemoIntegrationTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }
}
