package com.dlz.lens.admin.persistence;

import com.dlz.db.DB;
import com.dlz.db.core.DlzDbAdapter;
import com.dlz.db.spring.config.SpringDlzDbAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 双库存储测试：验证事务位于命名文件并恢复上下文、紧凑日志无需嵌套快照即可恢复、双库接收恢复字典并核对未完成检查点、跨提交恢复并合并迟到事实、重放、以及全新库对不允许导入旧单库且拒绝缺失/无关文件。
 */
class SplitStoreTest {
    @TempDir Path directory;

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
                AdminDataSourceConfiguration.class, SpringDlzDbAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class, TransactionAutoConfiguration.class))
                .withPropertyValues("dlz.lens.storage.path=" + directory.resolve("legacy.db"));
    }

    @Test
    void transactionsStayOnNamedFileAndRestoreContext() {
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            var original = DB.ds.getDataSource();
            var pool = Executors.newFixedThreadPool(2);
            var main = directory.resolve("main db.sqlite");
            var events = directory.resolve("events.sqlite");
            try (var a = new LensSqliteStore(main); var b = new LensSqliteStore(events)) {
                for (var store : new LensSqliteStore[]{a,b})
                    store.write(j -> j.update("create table probe(id integer primary key)"));
                var jobs = new java.util.ArrayList<Future<?>>();
                for (int i=0; i<20; i++) {
                    int n = i;
                    jobs.add(pool.submit(() -> {
                        var store = n % 2 == 0 ? a : b;
                        store.write(j -> j.update("insert into probe values (?)", n));
                        assertThatThrownBy(() -> store.write(j -> {
                            j.update("insert into probe values (?)", n+100);
                            throw new IllegalStateException("rollback");
                        })).hasStackTraceContaining("rollback");
                        assertThat(DB.ds.getDataSource()).isSameAs(original);
                    }));
                }
                for (var job : jobs) job.get(15,TimeUnit.SECONDS);
                a.close();
                int count = b.read(j -> j.queryForObject("select count(*) from probe where id%2=1",Integer.class));
                assertThat(count).isEqualTo(10);
            } finally {
                pool.shutdownNow();
            }
            for (var file : new Path[]{main,events}) {
                assertThat(file).exists();
                try (var reopened = new LensSqliteStore(file)) {
                    int sum = reopened.read(j -> j.queryForObject("select sum(id) from probe",Integer.class));
                    assertThat(sum).isEqualTo(file.equals(main) ? 90 : 100);
                }
            }
        });
    }

    private com.dlz.lens.protocol.transport.EventBatch sample(int seq, int offset, int count) {
        var b = new com.dlz.lens.protocol.transport.EventBatch();
        b.setBuildIdentity(com.dlz.lens.admin.config.BuildIdentities.detect("fixture","1"));
        b.getBuildIdentity().setStartedAt(1);
        b.setInstanceId("one");
        b.setBootId("boot");
        b.setBatchSequence(seq);
        for (int i = 0; i < count; i++) {
            var event = new com.dlz.lens.protocol.model.EventRecord();
            event.setStoryInstanceId("local");
            event.setId("event-" + (offset+i));
            event.setTimestamp(1700000000000L + offset + i);
            event.setSql("select id from orders where id=?");
            event.setType(com.dlz.lens.protocol.model.ExecuteType.SELECT);
            b.getEvents().add(event);
        }
        var completion = new com.dlz.lens.protocol.transport.TraceCompletion();
        completion.setStoryInstanceId("local");
        completion.setHttpStatus(200);
        b.getCompletions().add(completion);
        return b;
    }

    @Test
    void packedJournalRestoresWithoutNestedSnapshots() {
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            var database=new EvidenceDatabase(context.getBean(javax.sql.DataSource.class),"sqlite");
            var config=new com.dlz.lens.admin.config.LensAdminProperties();
            config.setPerformanceEnabled(true);
            for (int round=0;round<2;round++) {
                var processor=new com.dlz.lens.admin.ingestion.AdminEventProcessor(
                        new com.dlz.lens.admin.config.AdminProcessingConfig());
                processor.start();
                var attachment=new EvidencePersistence(database,processor,config);
                var receiver=new com.dlz.lens.admin.ingestion.EventIngestionService(processor,database,10000,90,true);
                try {
                    if(round==0){
                        var b=sample(1,0,25);
                        for(var e:b.getEvents())e.getCallStack().add(
                                new com.dlz.lens.protocol.model.StackFrame("demo.App","run","App.java",55));
                        assertThat(receiver.accept(b).getAcceptedCount()).isEqualTo(26);
                        assertThat(receiver.accept(b).getDuplicateCount()).isEqualTo(26);
                    }
                    for(int i=0;i<500 && !receiver.getDiagnostics().get("pendingBatches").equals(0);i++)
                        Thread.sleep(10);
                    assertThat(processor.getStorage().getTrace("local").getRecords()).hasSize(25);
                    assertThat(database.list("events",1)).isEmpty();
                    assertThat(database.list("request-traces",1)).isEmpty();
                    assertThat(database.list("ingest-batches",1).get(0).getJson()).contains("lensPacked1");
                } finally {
                    receiver.shutdownProjection();
                    attachment.close();
                    processor.close();
                }
                database=new EvidenceDatabase(context.getBean(javax.sql.DataSource.class),"sqlite");
            }
        });
    }

    @Test
    void splitReceiverRestoresDictionaryAndReconcilesUnfinishedCheckpoint() {
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            var config=new com.dlz.lens.admin.config.LensAdminProperties();
            var c=config.getStorage();
            c.setMode("split");
            c.getMain().setPath(directory.resolve("summary.db").toString());
            c.getEvents().setPath(directory.resolve("facts.db").toString());
            var batch=sample(1,0,150);
            for(var e:batch.getEvents()) e.getCallStack().add(
                    new com.dlz.lens.protocol.model.StackFrame("demo.App","run","App.java",55));
            for(int round=0;round<2;round++) {
                var split=new SplitJournal(c);
                var db=new EvidenceDatabase(context.getBean(javax.sql.DataSource.class),"sqlite",split);
                var processor=new com.dlz.lens.admin.ingestion.AdminEventProcessor(
                        new com.dlz.lens.admin.config.AdminProcessingConfig());
                processor.start();
                var persistence=new EvidencePersistence(db,processor,config);
                var receiver=new com.dlz.lens.admin.ingestion.EventIngestionService(processor,db,10000,90,true);
                try {
                    if(round==0) assertThat(receiver.accept(batch).getAcceptedCount()).isEqualTo(151);
                    for(int i=0;i<200 && !receiver.getDiagnostics().get("pendingBatches").equals(0);i++)
                        Thread.sleep(20);
                    assertThat(receiver.getDiagnostics()).containsEntry("pendingBatches",0).containsEntry("indexFailures",0L);
                    var trace=processor.getStorage().getTrace("local");
                    assertThat(trace.getRecords()).hasSize(150);
                    assertThat(trace.getRecords().get(0).getCallStack()).hasSize(1);
                    assertThat(receiver.accept(batch).getDuplicateCount()).isEqualTo(151);
                    int total=split.main.read(j->j.queryForObject("select sum(event_count) from lens_execution",Integer.class));
                    assertThat(total).isEqualTo(150);
                } finally {
                    receiver.shutdownProjection();
                    persistence.close();
                }
                // Simulate interruption after the main commit but before the detail checkpoint.
                if(round==0) try(var conn=java.sql.DriverManager.getConnection("jdbc:sqlite:"+c.getEvents().getPath());
                                 var statement=conn.createStatement()){
                    statement.executeUpdate("update lens_batch_work set done=0");
                    statement.executeUpdate("update lens_projection_work set applied=0");
                }
            }
        });
    }

    @Test
    void recoverAcrossCommitsAndMergeLateFacts() {
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            var main = directory.resolve("main.sqlite");
            var events = directory.resolve("events.sqlite");
            var batch = LensEventStore.prepare(sample(1,0,150));
            var late = LensEventStore.prepare(sample(2,149,2));
            try (var b = new LensSqliteStore(events)) {
                var journal = new LensEventStore(b);
                var ack = journal.append(java.util.List.of(batch)).get(0);
                assertThat(ack.isDurable()).isTrue();
                assertThat(ack.getAcceptedCount()).isEqualTo(151);
                assertThatThrownBy(() -> journal.append(java.util.List.of(late,
                        LensEventStore.prepare(sample(1,222,1))))).hasStackTraceContaining("Conflicting batch");
                var bad = sample(3,149,2);
                bad.getEvents().get(0).setSql("delete from other");
                assertThatThrownBy(() -> journal.append(java.util.List.of(LensEventStore.prepare(bad))))
                        .hasStackTraceContaining("conflicting fact");
            }
            try (var a = new LensSqliteStore(main); var b = new LensSqliteStore(events)) {
                var journal = new LensEventStore(b);
                var meta = new LensMetadataStore(a);
                var work = journal.pending(1).get(0);
                assertThat(meta.project(journal,work)).isTrue();
                // Close both databases before the work confirmation.
            }
            try (var a = new LensSqliteStore(main); var b = new LensSqliteStore(events)) {
                var journal = new LensEventStore(b);
                var meta = new LensMetadataStore(a);
                var old = journal.pending(1).get(0);
                assertThat(meta.project(journal,old)).isFalse();
                var ack = journal.append(java.util.List.of(batch,late));
                assertThat(ack.get(0).getDuplicateCount()).isEqualTo(151);
                assertThat(ack.get(1).getAcceptedCount()).isEqualTo(1);
                assertThat(ack.get(1).getDuplicateCount()).isEqualTo(2);
                journal.finish(old);
                var next = journal.pending(1).get(0);
                assertThat(meta.project(journal,next)).isTrue();
                assertThat(meta.project(journal,old)).isFalse();
                journal.finish(next);
                assertThat(journal.pending(1)).isEmpty();
                int count = a.read(j -> j.queryForObject("select sum(event_count) from lens_execution",Integer.class));
                assertThat(count).isEqualTo(151);
            }
        });
    }


    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="lens.replay.events", matches="[0-9]+")
    void replay() {
        int size = Integer.getInteger("lens.replay.events");
        assertThat(size).isBetween(1,10000);
        var stream = new java.util.ArrayList<com.dlz.lens.protocol.transport.EventBatch>();
        for (int offset=0; offset<size; offset+=100) {
            var b = sample(stream.size()+1,offset,Math.min(size-offset,100));
            if (offset+100<size) b.getCompletions().clear();
            stream.add(b);
        }
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            long start = System.nanoTime();
            var database = new EvidenceDatabase(context.getBean(javax.sql.DataSource.class),"sqlite");
            var processor = new com.dlz.lens.admin.ingestion.AdminEventProcessor(
                    new com.dlz.lens.admin.config.AdminProcessingConfig());
            processor.start();
            var attachment = new EvidencePersistence(database,processor,
                    new com.dlz.lens.admin.config.LensAdminProperties());
            try {
                var receiver = new com.dlz.lens.admin.ingestion.EventIngestionService(processor,database,10000,90);
                long ready = System.nanoTime();
                int received = stream.stream().mapToInt(b -> receiver.accept(b).getAcceptedCount()).sum();
                long done = System.nanoTime();
                assertThat(received).isEqualTo(size+1);
                assertThat(receiver.getDiagnostics().get("pendingBatches")).isEqualTo(0);
                assertThat(processor.getStorage().getTrace("local").getRecords()).hasSize(size);
                System.out.printf("REPLAY legacy events=%d batches=%d startupMs=%d acceptMs=%d%n",
                        size,stream.size(),(ready-start)/1000000,(done-ready)/1000000);
            } finally {
                attachment.close();
                processor.close();
            }
            try (var a = new LensSqliteStore(directory.resolve("main.sqlite"));
                 var b = new LensSqliteStore(directory.resolve("events.sqlite"))) {
                var journal = new LensEventStore(b);
                var meta = new LensMetadataStore(a);
                long ready = System.nanoTime();
                int accepted = 0;
                for (var batch : stream) {
                    var ack = journal.append(java.util.List.of(LensEventStore.prepare(batch))).get(0);
                    accepted += ack.getAcceptedCount();
                }
                long committed = System.nanoTime();
                assertThat(accepted).isEqualTo(size+1);
                var work = journal.pending(10);
                assertThat(work).hasSize(1);
                assertThat(meta.project(journal,work.get(0))).isTrue();
                journal.finish(work.get(0));
                long done = System.nanoTime();
                int count = a.read(j -> j.queryForObject("select sum(event_count) from lens_execution",Integer.class));
                assertThat(count).isEqualTo(size);
                System.out.printf("REPLAY split-prototype events=%d batches=%d acceptMs=%d projectionMs=%d%n",
                        size,stream.size(),(committed-ready)/1000000,(done-committed)/1000000);
            }
        });
    }

    @Test
    void freshPairNeverImportsLegacyAndRejectsMissingOrUnrelatedFile() {
        runner().run(context -> {
            context.getBean(DlzDbAdapter.class);
            var old = directory.resolve("lens.db");
            java.nio.file.Files.writeString(old,"legacy untouched");
            try (var pair = new LensStorePair(directory)) {
                assertThat(pair.events.pending(1)).isEmpty();
                pair.events.append(java.util.List.of(LensEventStore.prepare(sample(1,0,1))));
            }
            try (var pair = new LensStorePair(directory)) {
                var work = pair.events.pending(1).get(0);
                assertThat(pair.metadata.project(pair.events,work)).isTrue();
                pair.events.finish(work);
            }
            var second = directory.resolve("second");
            try (var pair = new LensStorePair(second)) {
                assertThat(pair.events.pending(1)).isEmpty();
            }
            var detail = directory.resolve(LensStorePair.EVENTS);
            java.nio.file.Files.move(detail,directory.resolve("held.db"));
            assertThatThrownBy(() -> new LensStorePair(directory)).hasMessageContaining("Missing");
            assertThat(detail).doesNotExist();
            java.nio.file.Files.copy(second.resolve(LensStorePair.EVENTS),detail);
            assertThatThrownBy(() -> new LensStorePair(directory)).hasMessageContaining("Mismatched");
            assertThat(java.nio.file.Files.readString(old)).isEqualTo("legacy untouched");
        });
    }
}
