package com.dlz.lens.redis;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.protocol.ProtocolVersion;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Actual Lettuce codec/network/future execution against an isolated RESP2 fixture. */
class LettuceWireCaptureTest {
    @Test void nativeLettuceCommandsKeepBusinessCallerAndDoNotRetainWirePayload() throws Exception {
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig()); collector.start();
        try (RespFixture fixture = new RespFixture()) {
            RedisClient client = RedisClient.create("redis://127.0.0.1:" + fixture.port());
            client.setOptions(ClientOptions.builder().protocolVersion(ProtocolVersion.RESP2).build());
            try (StatefulRedisConnection<String, String> nativeConnection = client.connect()) {
                StatefulRedisConnection<String, String> connection = LensLettuce.wrap(nativeConnection, collector);
                RuntimeTraceContext context = new RuntimeTraceContext("wire-redis"); RuntimeTraceContext.bind(context);
                try {
                    assertEquals("private-response", example.redis.LettuceUseCase.lookup(connection, "customer:private-key"));
                    assertEquals("private-response", connection.async().get("customer:private-key").get(3, TimeUnit.SECONDS));
                    assertThrows(RedisCommandExecutionException.class, () -> connection.sync().set("customer:private-key", "private-value"));
                    collector.completeTrace(context, 200, null);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while (collector.getEvidence().size() < 3 && System.nanoTime() < deadline) Thread.sleep(10);
                    List<CaptureRecord> records = collector.getEvidence().getLatest(10);
                    assertEquals(3, records.size());
                    CaptureRecord business = records.stream().filter(record -> record.getCaller() != null
                            && "example.redis.LettuceUseCase".equals(record.getCaller().getClassName())).findFirst().get();
                    assertEquals("lookup", business.getCaller().getMethodName());
                    for (CaptureRecord record : records) {
                        assertFalse(record.getSql().contains("private"));
                        assertEquals(context.getStoryInstanceId(), record.getStoryInstanceId());
                        assertEquals(business.getRedisKeyFingerprint(), record.getRedisKeyFingerprint());
                    }
                    assertFalse(records.stream().filter(CaptureRecord::isError).findFirst().get().getErrorMessage().contains("wire-secret"));
                } finally { RuntimeTraceContext.unbind(); }
            } finally { client.shutdown(0, 1, TimeUnit.SECONDS); }
        } finally { collector.stop(); }
    }

    private static final class RespFixture implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "lens-redis-resp-fixture"); thread.setDaemon(true); return thread;
        });
        volatile Socket socket;
        RespFixture() throws IOException {
            executor.submit(() -> {
                try (Socket accepted = server.accept()) {
                    socket = accepted;
                    InputStream input = accepted.getInputStream(); OutputStream output = accepted.getOutputStream();
                    while (!accepted.isClosed()) {
                        List<String> command = readCommand(input);
                        if (command == null) break;
                        String operation = command.get(0).toUpperCase(java.util.Locale.ROOT);
                        String reply = "PING".equals(operation) ? "+PONG\r\n" : "GET".equals(operation)
                                ? "$16\r\nprivate-response\r\n" : "SET".equals(operation)
                                ? "-ERR password=wire-secret\r\n" : "+OK\r\n";
                        output.write(reply.getBytes(StandardCharsets.UTF_8)); output.flush();
                    }
                } catch (IOException ignored) { /* Socket teardown is expected. */ }
            });
        }
        int port() { return server.getLocalPort(); }
        private List<String> readCommand(InputStream input) throws IOException {
            String header = line(input);
            if (header == null) return null;
            if (!header.startsWith("*")) throw new IOException("expected RESP array");
            int count = Integer.parseInt(header.substring(1)); List<String> result = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String bulk = line(input); int length = Integer.parseInt(bulk.substring(1));
                byte[] bytes = new byte[length]; int read = 0;
                while (read < length) {
                    int next = input.read(bytes, read, length - read);
                    if (next < 0) throw new EOFException(); read += next;
                }
                if (input.read() != '\r' || input.read() != '\n') throw new IOException("invalid RESP bulk ending");
                result.add(new String(bytes, StandardCharsets.UTF_8));
            }
            return result;
        }
        private String line(InputStream input) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int value; (value = input.read()) != -1; ) {
                if (value == '\r') {
                    if (input.read() != '\n') throw new IOException("invalid RESP line ending");
                    return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                }
                bytes.write(value);
            }
            return null;
        }
        @Override public void close() throws IOException {
            if (socket != null) socket.close(); server.close(); executor.shutdownNow();
        }
    }
}
