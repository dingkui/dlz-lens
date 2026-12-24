package com.dlz.lens.starter3;

import com.dlz.lens.starter.config.LensClientAutoConfiguration;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.transport.EventBatch;
import com.dlz.lens.http.HttpAutoConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the Spring 5 compiled HTTP plugin on a Spring 6 WebClient and the actual gzip HTTP transport. */
class WebClientRemoteReportingTest {
    @ParameterizedTest
    @ValueSource(ints = {200, 502, 599})
    void spring6WebClientFinishesAndReportsResponseToRemoteServer(int status) throws Exception {
        AtomicReference<EventBatch> received = new AtomicReference<>();
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> encoding = new AtomicReference<>();
        AtomicReference<ClientRequest> outgoing = new AtomicReference<>();
        CountDownLatch delivered = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/lens/api/ingest/v1/events", exchange -> {
            try {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                encoding.set(exchange.getRequestHeaders().getFirst("Content-Encoding"));
                EventBatch batch;
                try (GZIPInputStream input = new GZIPInputStream(exchange.getRequestBody())) {
                    batch = new ObjectMapper().readValue(input, EventBatch.class);
                    if (!batch.getEvents().isEmpty()) received.set(batch);
                }
                byte[] acknowledgement = new ObjectMapper().createObjectNode().put("bootId",batch.getBootId()).put("batchSequence",batch.getBatchSequence()).put("durable",true).put("acceptedCount",batch.getEvents().size()+batch.getCompletions().size()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, acknowledgement.length);
                exchange.getResponseBody().write(acknowledgement);
            } catch (Throwable error) {
                serverFailure.set(error);
            } finally {
                exchange.close();
                if (received.get() != null || serverFailure.get() != null) delivered.countDown();
            }
        });
        server.start();
        try {
            new WebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            LensClientAutoConfiguration.class, HttpAutoConfiguration.class))
                    .withPropertyValues(
                            "dlz.lens.enabled=true",
                                                        "dlz.lens.app-name=webclient-spring6",
                            "dlz.lens.server-url=http://127.0.0.1:"
                                    + server.getAddress().getPort(),
                            "dlz.lens.token=webclient-test-token",
                            "dlz.lens.spool-enabled=false",
                            "dlz.lens.transport-batch-size=1",
                            "dlz.lens.transport-flush-interval-ms=50")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).hasBean("dlzWebClientCustomizer");
                        WebClient.Builder builder = WebClient.builder().exchangeFunction(request -> {
                            outgoing.set(request);
                            return Mono.just(ClientResponse.create(HttpStatusCode.valueOf(status))
                                    .header("Content-Type", "text/plain")
                                    .header("Content-Length", "7").body("payload").build());
                        });
                        context.getBean(WebClientCustomizer.class).customize(builder);
                        RuntimeTraceContext.bind(new RuntimeTraceContext("webclient-trace"));
                        try {
                            String body = builder.build().get().uri("http://inventory/orders")
                                    .exchangeToMono(response -> response.bodyToMono(String.class))
                                    .block(Duration.ofSeconds(5));
                            assertThat(body).isEqualTo("payload");
                        } finally {
                            RuntimeTraceContext.unbind();
                        }
                        assertThat(outgoing.get().headers().getFirst("X-Trace-Id")).isEqualTo("webclient-trace");
                        assertThat(delivered.await(5, TimeUnit.SECONDS)).as("remote event delivered").isTrue();
                        assertThat(serverFailure.get()).isNull();
                        assertThat(authorization.get()).isEqualTo("Bearer webclient-test-token");
                        assertThat(encoding.get()).isEqualTo("gzip");
                        assertThat(received.get().getAppName()).isEqualTo("webclient-spring6");
                        assertThat(received.get().getEvents()).hasSize(1);
                        EventRecord event = received.get().getEvents().get(0);
                        assertThat(event.getType()).isEqualTo(ExecuteType.HTTP);
                        assertThat(event.getDataSourceName()).isEqualTo("webclient");
                        assertThat(event.getTraceId()).isEqualTo("webclient-trace");
                        assertThat(event.getHttpDetails().getStatusCode()).isEqualTo(status);
                        assertThat(event.getHttpDetails().getResponseBodyBytes()).isEqualTo(7);
                        assertThat(event.isSuccess()).isEqualTo(status < 400);
                    });
        } finally {
            server.stop(0);
        }
    }
}
