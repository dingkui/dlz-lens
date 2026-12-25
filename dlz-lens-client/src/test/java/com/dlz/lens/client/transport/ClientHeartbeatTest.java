package com.dlz.lens.client.transport;

import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.protocol.transport.EventBatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import static org.assertj.core.api.Assertions.*;

/**
 * 客户端心跳与容量测试：验证无业务事件时也能上报安装状态心跳，以及 spool 容量为 0 或满时不会变成无限制。
 */
class ClientHeartbeatTest {
    @TempDir Path directory;
    @Test void reportsInstalledStateWithoutBusinessEvents() throws Exception {
        LinkedBlockingQueue<EventBatch> batches=new LinkedBlockingQueue<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/lens/api/ingest/v1/events",e->{
            EventBatch batch;
            try (GZIPInputStream input=new GZIPInputStream(e.getRequestBody())) { batch=new ObjectMapper().readValue(input,EventBatch.class); batches.add(batch); }
            com.dlz.lens.protocol.transport.EventAcknowledgement ack=new com.dlz.lens.protocol.transport.EventAcknowledgement();
            ack.setBootId(batch.getBootId());ack.setBatchSequence(batch.getBatchSequence());
            byte[] response=new ObjectMapper().writeValueAsBytes(ack);
            e.sendResponseHeaders(200,response.length);e.getResponseBody().write(response);e.close();
        });server.start();
        LensClientProperties p=new LensClientProperties();p.setServerUrl("http://127.0.0.1:"+server.getAddress().getPort());p.setToken("test");
        try(RemoteHttpEventTransport t=new RemoteHttpEventTransport(p,com.dlz.lens.client.context.BuildIdentities.detect("app","test"),()->Collections.singletonMap("jdbc","NO_INSTANCE"))) {
            EventBatch batch=batches.poll(5,TimeUnit.SECONDS);
            assertThat(batch).isNotNull();assertThat(batch.getEvents()).isEmpty();
            assertThat(batch.getIntegrations()).containsEntry("jdbc","NO_INSTANCE");
            assertThat(batch.getBootId()).isNotBlank();assertThat(batch.getStatusObservedAt()).isPositive();
            assertThat(batches.poll(200,TimeUnit.MILLISECONDS)).isNull();
        } finally {server.stop(0);}
    }
    @Test void zeroOrFullSpoolCapacityNeverBecomesUnlimited() throws Exception {
        assertThat(new FileEventSpool(directory.resolve("zero"),0).write(new EventBatch())).isFalse();
        assertThat(new FileEventSpool(directory.resolve("small"),1).write(new EventBatch())).isFalse();
        FileEventSpool working=new FileEventSpool(directory.resolve("normal"),100000);
        assertThat(working.write(new EventBatch())).isTrue();assertThat(working.oldest()).isNotNull();
        working.acknowledge(working.oldest());assertThat(working.oldest()).isNull();
    }
}
