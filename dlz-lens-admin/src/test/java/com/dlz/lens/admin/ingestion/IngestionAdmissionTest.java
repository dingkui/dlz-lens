package com.dlz.lens.admin.ingestion;

import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ResponseEntity;

import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 接收准入测试：验证在读取请求体之前拒绝超限请求，并在失败时释放许可。
 */
class IngestionAdmissionTest {
    @Test
    void rejectsBeforeReadingAndReleasesPermitsOnFailure() throws Exception {
        var controller = new EventIngestionController(null);
        var pool = Executors.newFixedThreadPool(16);
        var entered = new CountDownLatch(16);
        var release = new CountDownLatch(1);
        try {
            var tasks = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 16; i++) {
                tasks.add(pool.submit(() -> {
                    var stalled = new MockHttpServletRequest() {
                        @Override
                        public ServletInputStream getInputStream() {
                            entered.countDown();
                            try {
                                if (!release.await(10,TimeUnit.SECONDS)) throw new AssertionError("stalled");
                            } catch (InterruptedException e) {
                                throw new AssertionError(e);
                            }
                            throw new IllegalArgumentException("invalid upload");
                        }
                    };
                    var result = (ResponseEntity<?>) controller.ingest(stalled).getResult();
                    assertThat(result.getStatusCode().value()).isEqualTo(400);
                }));
            }
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            for (int i=0; i<84; i++) {
                var request = new MockHttpServletRequest() {
                    @Override
                    public ServletInputStream getInputStream() {
                        throw new AssertionError("overloaded receiver consumed the body");
                    }
                };
                var result = (ResponseEntity<?>) controller.ingest(request).getResult();
                assertThat(result.getStatusCode().value()).isEqualTo(429);
                assertThat(result.getHeaders().getFirst("Retry-After")).isEqualTo("1");
            }
            release.countDown();
            for (var task : tasks) task.get(10,TimeUnit.SECONDS);
            var oversized = new MockHttpServletRequest();
            oversized.setContent(new byte[4*1024*1024+1]);
            var result = (ResponseEntity<?>) controller.ingest(oversized).getResult();
            assertThat(result.getStatusCode().value()).isEqualTo(413);
        } finally {
            release.countDown();
            pool.shutdownNow();
            controller.stop();
        }
    }
}
