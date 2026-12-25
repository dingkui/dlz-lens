package com.dlz.lens.it.minimal;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import java.util.HashMap;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import static org.assertj.core.api.Assertions.assertThat;

class MinimalConsumerTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class Application {}

    @Test void environmentOnlyUsesSpringApplicationName() throws Exception {
        verifyHeartbeat(false);
    }

    @Test void environmentOnlyWithoutYamlOrExplicitEnable() throws Exception {
        verifyHeartbeat(true);
    }

    private void verifyHeartbeat(boolean explicitIdentity) throws Exception {
        // This project deliberately has no Web, Jackson, database or adapter dependencies of its own.
        for (String name : new String[]{"org.springframework.web.client.RestTemplate",
                "org.apache.ibatis.session.SqlSessionFactory", "org.springframework.data.redis.core.RedisTemplate",
                "io.lettuce.core.RedisClient", "okhttp3.OkHttpClient", "feign.Client", "ch.qos.logback.classic.Logger"}) {
            assertThat(isPresent(name)).as(name + " must remain absent from consumer classpath").isFalse();
        }
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<String> auth = new LinkedBlockingQueue<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/custom/api/ingest/v1/events", exchange -> {
            try (GZIPInputStream input = new GZIPInputStream(exchange.getRequestBody());
                    ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                auth.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                reports.add(new String(output.toByteArray(), StandardCharsets.UTF_8));
                com.fasterxml.jackson.databind.JsonNode batch = new com.fasterxml.jackson.databind.ObjectMapper().readTree(output.toByteArray());
                String ack = "{\"bootId\":\"" + batch.path("bootId").asText() + "\",\"batchSequence\":" + batch.path("batchSequence").asLong() + ",\"durable\":false}";
                byte[] response = ack.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally { exchange.close(); }
        });
        server.start();
        Map<String,Object> vars = new HashMap<>();
        vars.put("SPRING_APPLICATION_NAME", "minimal-consumer");
        vars.put("DLZ_LENS_SERVER_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/custom");
        vars.put("DLZ_LENS_TOKEN", "minimal-test-token");
        if (explicitIdentity) {
            vars.put("DLZ_LENS_APP_NAME", "minimal-worker");
            vars.put("DLZ_LENS_BUILD_VERSION", "release-42");
            vars.put("DLZ_LENS_TASKS_ENABLED", "true");
            vars.put("DLZ_LENS_INSTANCE_ID", "worker-02");
        }
        try (ConfigurableApplicationContext context = start(vars)) {
            assertThat(context.getBean(ClientCaptureRuntime.class).isStarted()).isTrue();
            String report = reports.poll(10, TimeUnit.SECONDS);
            assertThat(context.containsBean("lensBackgroundTaskAdvisor")).isEqualTo(explicitIdentity);
            if (explicitIdentity) assertThat(report).contains("\"version\":\"release-42\"", "\"instanceId\":\"worker-02\"");
            else assertThat(report).contains("\"instanceId\":\"local\"");
            assertThat(report).contains(explicitIdentity ? "\"appName\":\"minimal-worker\"" : "\"appName\":\"minimal-consumer\"", "\"bootId\"", "\"integrations\"",
                    "\"jdbc\":\"NO_INSTANCE\"", "\"mybatis\":\"MISSING_DEPENDENCY\"");
            assertThat(auth.poll()).isEqualTo("Bearer minimal-test-token");
        } finally { server.stop(0); }
    }

    @Test void explicitDisableOverridesServerUrl() {
        Map<String,Object> vars = new HashMap<>();
        vars.put("DLZ_LENS_SERVER_URL", "http://127.0.0.1:8090");
        vars.put("DLZ_LENS_TOKEN", "minimal-test-token");
        vars.put("DLZ_LENS_ENABLED", "false");
        try (ConfigurableApplicationContext context = start(vars)) {
            assertThat(context.getBeansOfType(ClientCaptureRuntime.class)).isEmpty();
        }
    }

    private static ConfigurableApplicationContext start(Map<String,Object> vars) {
        StandardEnvironment env = new StandardEnvironment();
        String source = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        env.getPropertySources().replace(source, new SystemEnvironmentPropertySource(source, vars));
        return new SpringApplicationBuilder(Application.class).environment(env).web(WebApplicationType.NONE).run();
    }

    private static boolean isPresent(String name) {
        try { Class.forName(name); return true; }
        catch (ClassNotFoundException missing) { return false; }
    }
}
