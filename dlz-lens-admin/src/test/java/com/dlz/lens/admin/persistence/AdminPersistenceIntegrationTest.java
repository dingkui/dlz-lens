package com.dlz.lens.admin.persistence;

import static org.assertj.core.api.Assertions.*;

import com.dlz.db.DB;
import com.dlz.db.core.DlzDbAdapter;
import com.dlz.db.spring.config.SpringDlzDbAutoConfiguration;
import com.dlz.lens.admin.config.*;
import com.dlz.lens.admin.ingestion.*;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.ingestion.EventIngestionService;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;

import javax.sql.DataSource;

/**
 * Admin 持久化集成测试：验证持久确认与重复身份在数据库和接收器重启后保持、SQLite 写失败绝不确认或准入、失败批次可重试索引且清理不复活、目录观测计数在原始日志重放时不重复计数、重放修复重复且迟到新事件只终结一次、窗口满时恢复跳过被驱逐事件、WAL 锁等待与保留使用常规数据源、清理每个故事保留最新现场且只删除所选应用条目。
 */
class AdminPersistenceIntegrationTest {
    @TempDir Path directory;

    private ApplicationContextRunner runner(String filename) {
        return new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(
                                AdminDataSourceConfiguration.class,
                                        SpringDlzDbAutoConfiguration.class,
                                DataSourceTransactionManagerAutoConfiguration.class,
                                        TransactionAutoConfiguration.class))
                .withPropertyValues("dlz.lens.storage.path=" + directory.resolve(filename));
    }

    @Test
    void durableAckAndDuplicateIdentitySurviveDatabaseAndReceiverRestart() {
        EventBatch batch = batch("boot-a", 1, "event-one");
        runner("restart.db")
                .run(
                        context -> {
                            assertThat(context)
                                    .hasNotFailed()
                                    .hasSingleBean(DataSource.class)
                                    .hasSingleBean(DlzDbAdapter.class);
                            EvidenceDatabase database =
                                    new EvidenceDatabase(
                                            context.getBean(DataSource.class), "sqlite");
                            AdminEventProcessor processor =
                                    new AdminEventProcessor(new AdminProcessingConfig());
                            processor.start();
                            try {
                                EventIngestionService service =
                                        new EventIngestionService(processor, database, 100, 1);
                                EventAcknowledgement ack = service.accept(batch);
                                assertThat(ack.isDurable()).isTrue();
                                assertThat(ack.getBootId()).isEqualTo("boot-a");
                                assertThat(ack.getAcceptedCount()).isEqualTo(2);
                                assertThat(service.accept(batch).getDuplicateCount()).isEqualTo(2);
                                assertThat(processor.getStorage().size()).isEqualTo(1);
                                assertThat(database.list("ingest-batches", 100)).hasSize(1);
                                EventBatch altered = batch("boot-a", 1, "different-event");
                                assertThatThrownBy(() -> service.accept(altered))
                                        .isInstanceOf(IllegalArgumentException.class);
                                // Identical batch sequence under another boot is a separate
                                // delivery.
                                assertThat(
                                                service.accept(batch("boot-b", 1, "event-two"))
                                                        .getAcceptedCount())
                                        .isEqualTo(2);
                            } finally {
                                processor.close();
                                database.close();
                            }
                        });
        runner("restart.db")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            context.getBean(DlzDbAdapter.class);
                            EvidenceDatabase database =
                                    new EvidenceDatabase(
                                            context.getBean(DataSource.class), "sqlite");
                            AdminEventProcessor processor =
                                    new AdminEventProcessor(new AdminProcessingConfig());
                            processor.start();
                            try {
                                EventIngestionService service =
                                        new EventIngestionService(processor, database, 100, 1);
                                assertThat(processor.getStorage().getById("event-one")).isNotNull();
                                assertThat(
                                                processor
                                                        .getStorage()
                                                        .getTrace("request-boot-a")
                                                        .isEvidenceFinalized())
                                        .isTrue();
                                assertThat(service.accept(batch).getDuplicateCount()).isEqualTo(2);
                                assertThat(processor.getStorage().size()).isEqualTo(2);
                            } finally {
                                processor.close();
                                database.close();
                            }
                        });
    }

    @Test
    void sqliteWriteFailureNeverAcknowledgesOrAdmitsEvents() {
        runner("failure.db")
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            context.getBean(DlzDbAdapter.class);
                            EvidenceDatabase database =
                                    new EvidenceDatabase(
                                            context.getBean(DataSource.class), "sqlite");
                            AdminEventProcessor processor =
                                    new AdminEventProcessor(new AdminProcessingConfig());
                            processor.start();
                            try {
                                EventIngestionService service =
                                        new EventIngestionService(processor, database, 100, 1);
                                DB.jdbc.execute(
                                        "CREATE TRIGGER reject_lens_ingest BEFORE INSERT ON"
                                                + " lens_console_document WHEN NEW.namespace ="
                                                + " 'ingest-receipts' BEGIN SELECT RAISE(FAIL,"
                                                + " 'injected'); END");
                                assertThatThrownBy(
                                                () ->
                                                        service.accept(
                                                                batch("failure", 1, "retry-event")))
                                        .isInstanceOf(RuntimeException.class);
                                assertThat(database.list("ingest-batches", 100)).isEmpty();
                                assertThat(processor.getStorage().size()).isZero();
                                DB.jdbc.execute("DROP TRIGGER reject_lens_ingest");
                                assertThat(
                                                service.accept(batch("failure", 1, "retry-event"))
                                                        .isDurable())
                                        .isTrue();
                                assertThat(processor.getStorage().size()).isEqualTo(1);
                                EventBatch invalid = batch("wrong-version", 2, "invalid");
                                invalid.setSchemaVersion(999);
                                assertThatThrownBy(() -> service.accept(invalid))
                                        .isInstanceOf(IllegalArgumentException.class);
                                EventBatch oversized = batch("size", 1, "size");
                                for (int i = 0; i < 1000; i++)
                                    oversized.getEvents().add(new EventRecord());
                                assertThatThrownBy(() -> service.accept(oversized))
                                        .isInstanceOf(IllegalArgumentException.class);
                                EventBatch longIdentity = batch("x".repeat(257), 1, "size");
                                assertThatThrownBy(() -> service.accept(longIdentity))
                                        .isInstanceOf(IllegalArgumentException.class);
                            } finally {
                                processor.close();
                                database.close();
                            }
                        });
    }

    @Test
    void persistedBatchCanRetryAnIndexFailureAndClearDoesNotResurrectIt() {
        EventBatch batch = batch("index-failure", 1, "saved-fact");
        runner("clear.db")
                .run(
                        context -> {
                            context.getBean(DlzDbAdapter.class);
                            EvidenceDatabase database =
                                    new EvidenceDatabase(
                                            context.getBean(DataSource.class), "sqlite");
                            AdminEventProcessor processor =
                                    new AdminEventProcessor(new AdminProcessingConfig());
                            processor.start();
                            try {
                                new EvidencePersistence(
                                        database, processor, new LensAdminProperties());
                                EventIngestionService service =
                                        new EventIngestionService(processor, database, 100, 1);
                                java.util.concurrent.atomic.AtomicBoolean fail =
                                        new java.util.concurrent.atomic.AtomicBoolean(true);
                                processor.addListener(
                                        event -> {
                                            if (fail.getAndSet(false))
                                                throw new IllegalStateException("index injected");
                                        });
                                assertThat(service.accept(batch).isDurable()).isTrue();
                                assertThat(service.getDiagnostics().get("pendingBatches"))
                                        .isEqualTo(1);
                                EventBatch heartbeat = batch("heartbeat", 2, "unused");
                                heartbeat.getEvents().clear();
                                heartbeat.getCompletions().clear();
                                assertThat(service.accept(heartbeat).isDurable()).isFalse();
                                assertThat(service.getDiagnostics().get("pendingBatches"))
                                        .isEqualTo(0);
                                assertThat(database.list("ingest-batches", 100)).hasSize(1);
                                assertThat(service.accept(batch).getDuplicateCount()).isEqualTo(2);
                                assertThat(
                                                processor
                                                        .getStorage()
                                                        .getTrace("request-index-failure")
                                                        .isEvidenceFinalized())
                                        .isTrue();
                                assertThat(processor.getStorage().size()).isEqualTo(1);
                                processor.clear();
                                assertThat(service.accept(batch).getDuplicateCount()).isEqualTo(2);
                                assertThat(processor.getStorage().size()).isZero();
                                assertThat(database.list("ingest-batches", 100)).isEmpty();
                            } catch (Exception failure) {
                                throw new RuntimeException(failure);
                            } finally {
                                processor.close();
                            }
                        });
        runner("clear.db")
                .run(
                        context -> {
                            context.getBean(DlzDbAdapter.class);
                            EvidenceDatabase database =
                                    new EvidenceDatabase(
                                            context.getBean(DataSource.class), "sqlite");
                            AdminEventProcessor processor =
                                    new AdminEventProcessor(new AdminProcessingConfig());
                            processor.start();
                            try {
                                EventIngestionService service =
                                        new EventIngestionService(processor, database, 100, 1);
                                assertThat(service.accept(batch).getDuplicateCount()).isEqualTo(2);
                                assertThat(processor.getStorage().size()).isZero();
                            } finally {
                                processor.close();
                                database.close();
                            }
                        });
    }

    @Test
    void catalogObservationCountSurvivesRawJournalReplayWithoutDoubleCounting() {
        EventBatch original = batch("catalog", 1, "catalog-event");
        for (int restart = 0; restart < 2; restart++) {
            runner("catalog.db")
                    .run(
                            context -> {
                                context.getBean(DlzDbAdapter.class);
                                EvidenceDatabase database =
                                        new EvidenceDatabase(
                                                context.getBean(DataSource.class), "sqlite");
                                AdminEventProcessor processor =
                                        new AdminEventProcessor(new AdminProcessingConfig());
                                processor.start();
                                try {
                                    processor.setStoryStore(
                                            new CatalogRepository(database, 100, 100, 1));
                                    EventIngestionService service =
                                            new EventIngestionService(processor, database, 100, 1);
                                    service.accept(original);
                                    assertThat(
                                                    processor
                                                            .getStoryEngine()
                                                            .getCatalog()
                                                            .snapshot()
                                                            .getTypes())
                                            .hasSize(1);
                                    assertThat(
                                                    processor
                                                            .getStoryEngine()
                                                            .getCatalog()
                                                            .snapshot()
                                                            .getTypes()
                                                            .get(0)
                                                            .getObservationCount())
                                            .isEqualTo(1);
                                    processor.close();
                                    processor.getStoryEngine().close();
                                    // A trimmed per-request cache must not recount journal batches.
                                    com.fasterxml.jackson.databind.ObjectMapper mapper =
                                            new com.fasterxml.jackson.databind.ObjectMapper();
                                    com.fasterxml.jackson.databind.node.ObjectNode snapshot =
                                            (com.fasterxml.jackson.databind.node.ObjectNode)
                                                    mapper.readTree(
                                                            database.get("catalog", "snapshot"));
                                    snapshot.putArray("observedInstances");
                                    database.put(
                                            "catalog",
                                            "snapshot",
                                            mapper.writeValueAsString(snapshot),
                                            System.currentTimeMillis());
                                } catch (Exception failure) {
                                    throw new RuntimeException(failure);
                                } finally {
                                    processor.close();
                                    database.close();
                                }
                            });
        }
    }

    @Test
    void replayRepairsDuplicatesAndFinalizesOnlyOnceForNewLateEvents() {
        var config = new AdminProcessingConfig();
        config.setMaxRecords(1);
        try (var processor = new AdminEventProcessor(config)) {
            processor.start();
            var storage = processor.getStorage();
            var trace = new com.dlz.lens.admin.model.RequestTrace("big");
            var original = sqlEvent("first");
            trace.addRecord(original);
            trace.addRecord(sqlEvent("first"));
            trace.complete(System.currentTimeMillis(), 12, 200, null, null);
            trace.setEvidenceFinalized(true);
            storage.restoreTraces(java.util.List.of(trace));
            assertThat(trace.getSqlCount()).isEqualTo(1);
            var finalizations = new java.util.concurrent.atomic.AtomicInteger();
            processor.addTraceFinalizationListener(t -> finalizations.incrementAndGet());
            processor.collectBatch(java.util.List.of(sqlEvent("first"), sqlEvent("second"), sqlEvent("third")));
            assertThat(finalizations.get()).isEqualTo(1);
            processor.collect(sqlEvent("first"));
            assertThat(storage.getById("first")).isNotNull();
            assertThat(finalizations.get()).isEqualTo(1);
            assertThat(trace.getRecords()).hasSize(3);
            assertThat(trace.getSqlCount()).isEqualTo(3);
        }
    }

    private com.dlz.lens.admin.model.SqlRecord sqlEvent(String id) {
        var row = new com.dlz.lens.admin.model.SqlRecord();
        row.setId(id);
        row.setType(ExecuteType.SELECT);
        row.setSql("SELECT id FROM orders");
        row.setStoryInstanceId("big");
        return row;
    }

    @Test
    void recoverySkipsEvictedEventsOnlyWhenRestoredWindowIsFull() {
        var storage = new com.dlz.lens.admin.storage.InMemoryStorage(2, 10);
        var event = new com.dlz.lens.admin.model.SqlRecord();
        event.setId("first");
        event.setTimestamp(100);
        storage.restoreRecords(java.util.List.of(event));
        EventBatch old = batch("old", 1, "evicted");
        old.getCompletions().clear();
        old.getEvents().get(0).setTimestamp(50);
        assertThat(storage.restoredWindow().test(old)).isFalse();

        var next = new com.dlz.lens.admin.model.SqlRecord();
        next.setId("second");
        next.setTimestamp(200);
        storage.restoreRecords(java.util.List.of(event, next));
        var covered = storage.restoredWindow();
        assertThat(covered.test(old)).isTrue();
        old.getEvents().get(0).setTimestamp(150);
        assertThat(covered.test(old)).isFalse();
        old.getEvents().get(0).setId("first");
        assertThat(covered.test(old)).isTrue();
        old.getCompletions().add(batch("missing", 2, "other").getCompletions().get(0));
        assertThat(covered.test(old)).isFalse();
    }

    @Test
    void sqliteWalLockWaitAndRetentionUseTheNormalDataSource() {
        runner("locking.db")
                .run(
                        context -> {
                            context.getBean(DlzDbAdapter.class);
                            DataSource source = context.getBean(DataSource.class);
                            EvidenceDatabase database = new EvidenceDatabase(source, "sqlite");
                            java.util.concurrent.ExecutorService writer =
                                    java.util.concurrent.Executors.newSingleThreadExecutor();
                            try (java.sql.Connection lock = source.getConnection()) {
                                try (java.sql.Statement query = lock.createStatement();
                                        java.sql.ResultSet result =
                                                query.executeQuery("PRAGMA journal_mode")) {
                                    assertThat(result.next()).isTrue();
                                    assertThat(result.getString(1)).isEqualToIgnoringCase("wal");
                                }
                                try (java.sql.Statement query = lock.createStatement();
                                        java.sql.ResultSet result =
                                                query.executeQuery("PRAGMA busy_timeout")) {
                                    assertThat(result.next()).isTrue();
                                    assertThat(result.getInt(1)).isEqualTo(5000);
                                }
                                lock.setAutoCommit(false);
                                lock.createStatement()
                                        .executeUpdate(
                                                "INSERT INTO lens_console_meta"
                                                        + " (meta_key,meta_value) VALUES"
                                                        + " ('lock-test','held')");
                                java.util.concurrent.CountDownLatch attempting =
                                        new java.util.concurrent.CountDownLatch(1);
                                java.util.concurrent.Future<?> write =
                                        writer.submit(
                                                () -> {
                                                    attempting.countDown();
                                                    database.put(
                                                            "lock-test",
                                                            "waiting",
                                                            "{}",
                                                            System.currentTimeMillis());
                                                });
                                assertThat(
                                                attempting.await(
                                                        5, java.util.concurrent.TimeUnit.SECONDS))
                                        .isTrue();
                                assertThatThrownBy(
                                                () ->
                                                        write.get(
                                                                100,
                                                                java.util.concurrent.TimeUnit
                                                                        .MILLISECONDS))
                                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                                lock.commit();
                                write.get(5, java.util.concurrent.TimeUnit.SECONDS);
                                assertThat(database.get("lock-test", "waiting")).isEqualTo("{}");
                                long now = System.currentTimeMillis();
                                database.put("retention", "old", "{}", now - 3 * 86400000L);
                                database.put("retention", "newer", "{}", now - 10);
                                database.put("retention", "latest", "{}", now);
                                database.retain("retention", 1, 1);
                                assertThat(database.list("retention", 100))
                                        .extracting(EvidenceDatabase.Document::getId)
                                        .containsExactly("latest");
                            } catch (Exception failure) {
                                throw new RuntimeException(failure);
                            } finally {
                                writer.shutdownNow();
                                database.close();
                            }
                        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"legacy","compact","split"})
    void cleanupKeepsLatestPerStoryAndDeletesOnlySelectedApplicationsEntries(String mode) {
        var mixed=batch("latest",1,"latest");
        var old=batch("old",1,"old");
        mixed.getEvents().addAll(old.getEvents());
        mixed.getCompletions().addAll(old.getCompletions());
        var failed=batch("failed",1,"failed");
        failed.getCompletions().get(0).setHttpStatus(500);
        var other=batch("other",1,"other");
        other.setBuildIdentity(BuildIdentities.detect("other-app","test"));
        var batches=java.util.List.of(mixed,failed,other);
        long now=System.currentTimeMillis();
        for (var b : batches) {
            for (var e : b.getEvents()) {
                e.setTimestamp(now);
                e.setParameters(java.util.List.of(new SqlParameter("42","Integer")));
            }
            for (var c : b.getCompletions()) {
                c.setStartTime(now-("request-old".equals(c.getStoryInstanceId())?5000:100));
                c.setEndTime(now);
                c.setRouteTemplate("/orders");
            }
        }
        for (int pass=0;pass<3;pass++) {
            int phase=pass;
            runner("cleanup.db").run(context -> {
                var props=new LensAdminProperties();
                var config=props.getStorage();
                props.setPerformanceEnabled(!mode.equals("legacy"));
                config.setMode(mode.equals("split")?"split":"legacy");
                config.getMain().setPath(directory.resolve("main.db").toString());
                config.getEvents().setPath(directory.resolve("events.db").toString());
                var db=new EvidenceDatabase(context.getBean(DataSource.class),"sqlite",
                        config.isSplit()?new SplitJournal(config):null);
                var processor = new AdminEventProcessor(new AdminProcessingConfig());
                processor.start();
                var persistence=new EvidencePersistence(db,processor,props);
                processor.setStoryStore(new CatalogRepository(db,100,100,30));
                var catalog=new com.dlz.lens.admin.workspace.BusinessCatalog(processor,db);
                var service=new EventIngestionService(processor, db,100,30,props.isPerformanceEnabled());
                try {
                    if(phase==0) {
                        catalog.register("test-app","v2","test",null,"HTTP","GET","/unused","unused");
                        batches.forEach(service::accept);
                        assertThat(processor.cleanup("test-app",false)).isEqualTo(2);
                    } else {
                        for (int i=0;i<200 && !service.getDiagnostics().get("pendingBatches").equals(0);i++)
                            Thread.sleep(20);
                        assertThat(service.getDiagnostics().get("pendingBatches")).isEqualTo(0);
                    }
                    var storage=processor.getStorage();
                    assertThat(storage.getTrace("request-other")).isNotNull();
                    assertThat(storage.getTrace("request-old")).isNull();
                    assertThat(storage.getById("old")).isNull();
                    assertThat(service.accept(mixed).getDuplicateCount()).isEqualTo(4);
                    var q=java.util.Map.<String,Object>of("appName","test-app","limit",0);
                    if(phase<2) {
                        assertThat(storage.getTrace("request-latest").getRecords()).hasSize(1);
                        assertThat(storage.getTrace("request-failed")).isNotNull();
                        assertThat(catalog.read("console_entries",q).get("total")).isEqualTo(2);
                        if (config.isSplit()) assertThat(storage.getById("latest").caseSql.sql()).contains("42");
                        assertThat(processor.getStoryEngine().getCatalog().getTypes()).hasSize(3);
                    }
                    if (phase==1) assertThat(processor.cleanup("test-app",true)).isZero();
                    if (phase>0) {
                        assertThat(catalog.read("console_entries",q).get("total")).isEqualTo(0);
                        assertThat(storage.getAllTraces()).extracting(t->t.getStoryInstanceId()).containsExactly("request-other");
                        assertThat(storage.getLatest(100)).extracting(e->e.getId()).containsExactly("other");
                        var stories=processor.getStoryEngine().getCatalog();
                        assertThat(stories.getTypes()).hasSize(1);
                        assertThat(stories.getFamilies()).hasSize(1);
                        assertThat(stories.getRevisions()).hasSize(1);
                    }
                } finally {
                    service.shutdownProjection();
                    persistence.close();
                    processor.getStoryEngine().close();
                }
            });
        }
    }

    private EventBatch batch(String boot, long sequence, String id) {
        EventBatch batch = new EventBatch();
        batch.setBuildIdentity(BuildIdentities.detect("test-app", "test"));
        batch.setBootId(boot);
        batch.setInstanceId("instance");
        batch.setBatchSequence(sequence);
        EventRecord fact = new EventRecord();
        fact.setId(id);
        fact.setType(ExecuteType.SELECT);
        fact.setOperationType("SELECT");
        fact.setSql("SELECT id FROM orders WHERE id = ?");
        fact.setStoryInstanceId("request-" + boot);
        fact.setCostMs(1);
        batch.getEvents().add(fact);
        TraceCompletion completion = new TraceCompletion();
        completion.setStoryInstanceId("request-" + boot);
        completion.setTraceId("trace");
        completion.setRequestMethod("GET");
        completion.setRequestUrl("/orders");
        completion.setHttpStatus(200);
        batch.getCompletions().add(completion);
        return batch;
    }
}
