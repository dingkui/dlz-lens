package com.dlz.lens.client.transport;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/**
 * 投递确认与 spool 测试：验证背压重试复用同一请求体、只有身份匹配且完整计数的持久确认才移除 spool、关闭时取消网络并保留队列数据且不遗留发送线程、spool 容量与不同启动标识有界且文件名不冲突。
 */
class DeliveryAcknowledgementTest {
    @TempDir Path directory;

    @Test
    void retriesBackpressureWithoutSpoolUsingTheSameBody() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        ConcurrentLinkedQueue<String> attempts = new ConcurrentLinkedQueue<>();
        server.createContext("/lens/api/ingest/v1/events", exchange -> {
            try (GZIPInputStream input = new GZIPInputStream(exchange.getRequestBody())) {
                EventBatch batch = mapper.readValue(input, EventBatch.class);
                if (!batch.getEvents().isEmpty()) {
                    attempts.add(mapper.writeValueAsString(batch));
                    if (attempts.size() < 3) {
                        exchange.getResponseHeaders().set("Retry-After", "0");
                        exchange.sendResponseHeaders(attempts.size() == 1 ? 429 : 503, -1);
                        return;
                    }
                }
                EventAcknowledgement ack = new EventAcknowledgement();
                ack.setBootId(batch.getBootId());
                ack.setBatchSequence(batch.getBatchSequence());
                ack.setDurable(true);
                ack.setAcceptedCount(batch.getEvents().size());
                byte[] response = mapper.writeValueAsBytes(ack);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } finally {
                exchange.close();
            }
        });
        server.start();
        LensClientProperties config = properties(server);
        config.setSpoolEnabled(false);
        try (RemoteHttpEventTransport transport = new RemoteHttpEventTransport(config)) {
            transport.publish(new EventRecord());
            await(() -> attempts.size() == 3
                    && ((Number) transport.getDiagnostics().get("deliveredBatches")).longValue() >= 2);
            assertEquals(1, attempts.stream().distinct().count());
            assertEquals(0, transport.getDroppedCount());
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"204", "boot", "sequence", "durable", "count", "rejected", "negative"})
    void onlyMatchingDurableFullAcknowledgementRemovesSpool(String invalid) throws Exception {
        AtomicBoolean valid = new AtomicBoolean();
        AtomicInteger rejectedAttempts = new AtomicInteger();
        ConcurrentLinkedQueue<String> batchIdentities = new ConcurrentLinkedQueue<>();
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/lens/api/ingest/v1/events",
                exchange -> {
                    try {
                        EventBatch batch;
                        try (GZIPInputStream input =
                                new GZIPInputStream(exchange.getRequestBody())) {
                            batch = mapper.readValue(input, EventBatch.class);
                        }
                        boolean event = !batch.getEvents().isEmpty();
                        if (event)
                            batchIdentities.add(batch.getBootId() + ":" + batch.getBatchSequence());
                        EventAcknowledgement ack = new EventAcknowledgement();
                        ack.setBootId(batch.getBootId());
                        ack.setBatchSequence(batch.getBatchSequence());
                        ack.setDurable(true);
                        ack.setAcceptedCount(
                                batch.getEvents().size() + batch.getCompletions().size());
                        if (event && !valid.get()) {
                            rejectedAttempts.incrementAndGet();
                            if (invalid.equals("204")) {
                                exchange.sendResponseHeaders(204, -1);
                                return;
                            }
                            if (invalid.equals("boot")) ack.setBootId("another-boot");
                            if (invalid.equals("sequence"))
                                ack.setBatchSequence(batch.getBatchSequence() + 1);
                            if (invalid.equals("durable")) ack.setDurable(false);
                            if (invalid.equals("count")) ack.setAcceptedCount(0);
                            if (invalid.equals("rejected")) ack.setRejectedCount(1);
                            if (invalid.equals("negative")) {
                                ack.setAcceptedCount(-1);
                                ack.setDuplicateCount(2);
                            }
                        }
                        byte[] body = mapper.writeValueAsBytes(ack);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        try (RemoteHttpEventTransport transport =
                new RemoteHttpEventTransport(properties(server))) {
            transport.publish(new EventRecord());
            await(() -> pending() > 0 && rejectedAttempts.get() >= 2);
            assertEquals(
                    1,
                    batchIdentities.stream().distinct().count(),
                    "a replay must retain its original identity");
            valid.set(true);
            await(() -> pending() == 0);
            assertEquals(0, transport.getDroppedCount());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void closeCancelsNetworkAndPreservesQueuedFactsWithoutLeavingSenderAlive() throws Exception {
        CountDownLatch request = new CountDownLatch(1), release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/lens/api/ingest/v1/events",
                exchange -> {
                    request.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        RemoteHttpEventTransport transport = new RemoteHttpEventTransport(properties(server));
        try {
            assertTrue(request.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 10; i++) transport.publish(new EventRecord());
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), transport::close);
            assertEquals(false, transport.getDiagnostics().get("workerAlive"));
            assertEquals(0, transport.getQueueSize());
            int facts = 0;
            try (java.util.stream.Stream<Path> files = Files.list(directory)) {
                for (Path file :
                        (Iterable<Path>)
                                files.filter(p -> p.toString().endsWith(".pending"))::iterator) {
                    try (ObjectInputStream input =
                            new ObjectInputStream(Files.newInputStream(file))) {
                        facts += ((EventBatch) input.readObject()).getEvents().size();
                    }
                }
            }
            assertEquals(10, facts);
            transport.publish(new EventRecord());
            assertEquals(1, transport.getDroppedCount());
            assertEquals(0, transport.getQueueSize());
        } finally {
            release.countDown();
            transport.close();
            server.stop(0);
        }
    }

    @Test
    void spoolCapacityAndDistinctBootsAreBoundedWithoutFilenameCollisions() throws Exception {
        FileEventSpool full = new FileEventSpool(directory, 0);
        EventBatch first = new EventBatch();
        first.setBootId("first");
        first.setBatchSequence(1);
        assertFalse(full.write(first));
        assertEquals(0, pending());
        FileEventSpool spool = new FileEventSpool(directory, 1024 * 1024);
        assertTrue(spool.write(first));
        EventBatch second = new EventBatch();
        second.setBootId("second");
        second.setBatchSequence(1);
        assertTrue(spool.write(second));
        assertEquals(2, pending());
    }

    private LensClientProperties properties(HttpServer server) {
        LensClientProperties p = new LensClientProperties();
        p.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort());
        p.setTransportFlushIntervalMs(50);
        p.setSpoolEnabled(true);
        p.setSpoolPath(directory.toString());
        p.setSpoolMaxBytes(1024 * 1024);
        return p;
    }

    private long pending() {
        try (java.util.stream.Stream<Path> files = Files.list(directory)) {
            return files.filter(p -> p.toString().endsWith(".pending")).count();
        } catch (IOException failure) {
            return 0;
        }
    }

    private void await(BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(ready.getAsBoolean(), "delivery state did not settle");
    }
}
