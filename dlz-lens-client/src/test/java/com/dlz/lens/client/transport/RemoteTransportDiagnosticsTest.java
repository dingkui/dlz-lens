package com.dlz.lens.client.transport;

import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

/**
 * 远程传输诊断测试：验证等待、失败与恢复状态可被正确上报，且诊断信息不包含令牌或原始错误内容。
 */
class RemoteTransportDiagnosticsTest {
    @Test void reportsWaitingFailureAndRecoveryWithoutTokensOrRawErrors() throws Exception {
        AtomicInteger response = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/lens/api/ingest/v1/events", exchange -> {
            com.fasterxml.jackson.databind.ObjectMapper mapper=new com.fasterxml.jackson.databind.ObjectMapper();
            com.dlz.lens.protocol.transport.EventBatch batch;
            try(java.util.zip.GZIPInputStream input=new java.util.zip.GZIPInputStream(exchange.getRequestBody())) {
                batch=mapper.readValue(input,com.dlz.lens.protocol.transport.EventBatch.class);
            }
            com.dlz.lens.protocol.transport.EventAcknowledgement ack=new com.dlz.lens.protocol.transport.EventAcknowledgement();
            ack.setBootId(batch.getBootId());ack.setBatchSequence(batch.getBatchSequence());ack.setDurable(true);
            ack.setAcceptedCount(batch.getEvents().size()+batch.getCompletions().size());
            byte[] json=mapper.writeValueAsBytes(ack);exchange.sendResponseHeaders(response.get(),json.length);
            exchange.getResponseBody().write(json);exchange.close();
        });
        server.start();
        LensClientProperties p = new LensClientProperties();
        p.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort());
        p.setToken("private-token"); p.setTransportFlushIntervalMs(50);
        try (RemoteHttpEventTransport transport = new RemoteHttpEventTransport(p)) {
            assertThat(transport.getDiagnostics().get("state")).isEqualTo("WAITING");
            transport.publish(new CaptureRecord());
            awaitState(transport, "WARNING");
            assertThat((Long) transport.getDiagnostics().get("failedAttempts")).isGreaterThanOrEqualTo(1L);
            response.set(202); transport.publish(new CaptureRecord()); awaitState(transport, "READY");
            assertThat((Long) transport.getDiagnostics().get("deliveredBatches")).isGreaterThanOrEqualTo(1L);
            assertThat(transport.getDiagnostics().toString()).doesNotContain("private-token", "/events");
        } finally { server.stop(0); }
    }
    private void awaitState(RemoteHttpEventTransport transport, String state) throws Exception {
        long deadline = System.currentTimeMillis() + 3000;
        while (!state.equals(transport.getDiagnostics().get("state")) && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertThat(transport.getDiagnostics().get("state")).isEqualTo(state);
    }
}
