package com.dlz.lens.admin.ingestion;

import static org.junit.jupiter.api.Assertions.*;

import com.dlz.lens.admin.analysis.*;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.model.SqlRecord;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Admin 关闭顺序测试：验证即使目录保存或其他回调失败，也先完成最终保存再关闭持久化。
 */
class AdminShutdownTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closesPersistenceAfterFinalCatalogSaveEvenWhenSaveOrAnotherCallbackFails(boolean failSave)
            throws Exception {
        AdminEventProcessor processor = new AdminEventProcessor(new AdminProcessingConfig());
        CountDownLatch saving = new CountDownLatch(1),
                release = new CountDownLatch(1),
                databaseClosed = new CountDownLatch(1);
        AtomicBoolean catalogClosed = new AtomicBoolean();
        processor.setStoryStore(
                new StoryStore() {
                    public StoryCatalogSnapshot load() {
                        return new StoryCatalogSnapshot();
                    }

                    public void save(StoryCatalogSnapshot snapshot) throws Exception {
                        saving.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                        if (failSave) throw new IOException("injected final flush failure");
                    }

                    public void close() {
                        catalogClosed.set(true);
                    }
                });
        processor.addShutdownListener(
                () -> {
                    throw new IllegalStateException("independent callback failed");
                });
        processor.addShutdownListener(
                () -> {
                    assertTrue(catalogClosed.get());
                    databaseClosed.countDown();
                });
        processor.start();
        try {
            processor.close();
            assertTrue(saving.await(5, TimeUnit.SECONDS));
            assertFalse(processor.isStarted());
            assertFalse(processor.isShutdownComplete());
            assertEquals(1, databaseClosed.getCount());
            processor.collect(new SqlRecord());
            assertEquals(0, processor.getStorage().size());
            release.countDown();
            assertTrue(databaseClosed.await(5, TimeUnit.SECONDS));
            processor.getStoryEngine().close();
            assertTrue(processor.isShutdownComplete());
            assertEquals(1L, processor.getCaptureStatus().get("shutdownFailures"));
            if (failSave)
                assertEquals("IOException", processor.getStoryEngine().getLastStoreError());
        } finally {
            release.countDown();
            processor.close();
        }
    }
}
