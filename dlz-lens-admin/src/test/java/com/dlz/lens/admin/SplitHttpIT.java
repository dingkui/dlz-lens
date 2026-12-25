package com.dlz.lens.admin;

import com.dlz.lens.admin.persistence.EvidencePersistence;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.zip.GZIPOutputStream;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "dlz.lens.password=it-only-console","dlz.lens.mcp.read-token=it-only-read",
        "server.address=127.0.0.1","dlz.lens.performance-enabled=false","dlz.lens.ingestion-token=upload-test"})
/**
 * 双库模式 HTTP 集成测试：验证 JSONL/文件确认、持久化与重复批次回执行为。
 */
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SplitHttpIT {
    @TempDir static Path dir;
    @LocalServerPort int port;
    @Autowired EvidencePersistence storage;
    @Autowired com.dlz.lens.admin.ingestion.AdminEventProcessor collector;
    @DynamicPropertySource static void props(DynamicPropertyRegistry r){
        r.add("dlz.lens.storage.mode",()->"split");
        r.add("dlz.lens.storage.main.path",()->dir.resolve("main.db").toString());
        r.add("dlz.lens.storage.events.path",()->dir.resolve("events.db").toString());
        r.add("dlz.lens.file-queue-path",()->dir.resolve("inbox").toString());
    }

    private HttpResponse<String> send(String endpoint, String text,String token)throws Exception{
        byte[] raw=text.getBytes(StandardCharsets.UTF_8);
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw));
        var buf=new ByteArrayOutputStream();
        try(var gzip=new GZIPOutputStream(buf)){gzip.write(raw);}
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/lens/api/ingest/v1/"+endpoint))
                .header("Authorization","Bearer "+token).header("Content-Type","application/x-ndjson")
                .header("Content-Encoding","gzip").header("X-Lens-Digest",hash)
                .POST(HttpRequest.BodyPublishers.ofByteArray(buf.toByteArray())).build();
        return HttpClient.newHttpClient().send(req,HttpResponse.BodyHandlers.ofString());
    }

    @Test void durableLinesFilesAndDuplicateReceipts()throws Exception{
        String data="""
                {"kind":"batch","count":1,"data":{"buildIdentity":{"appName":"demo","buildId":"test"},"bootId":"boot","instanceId":"inst","batchSequence":1}}
                {"kind":"event","data":{"id":"one","storyInstanceId":"req","type":"SELECT","sql":"select 1","callStack":[{"className":"demo.App","methodName":"run","lineNumber":55}]}}
                """;
        assertThat(send("files",data,"bad").statusCode()).isEqualTo(401);
        assertThat(send("events"," ".repeat(10485761),"upload-test").statusCode()).isEqualTo(413);
        assertThat(send("events",data.replace("count\":1","count\":2"),"upload-test").statusCode()).isEqualTo(400);
        var ack=send("events",data,"upload-test");
        assertThat(ack.statusCode()).as(ack.body()).isEqualTo(200);
        assertThat(ack.body()).contains("\"durable\":true");
        assertThat(send("events",data,"upload-test").body()).contains("\"duplicateCount\":1");
        assertThat(send("events",data.replace("select 1","select 2"),"upload-test").statusCode()).isEqualTo(409);
        String next=data.replace("Sequence\":1","Sequence\":2").replace("\"one\"","\"two\"");
        assertThat(send("files",data+next,"upload-test").statusCode()).isEqualTo(200);

        for(int i=0;i<120 && count("events","lens_ingest_receipt")<2;i++) Thread.sleep(50);
        assertThat(count("events","lens_ingest_receipt")).isEqualTo(2);
        assertThat(count("events","lens_dictionary")).isEqualTo(1);
        assertThat(count("events","lens_fact")).isEqualTo(2);
        assertThat(count("events","lens_dict_ref")).isEqualTo(2);
        String completion="""
                {"kind":"batch","count":1,"data":{"buildIdentity":{"appName":"demo","buildId":"test"},"bootId":"boot","instanceId":"inst","batchSequence":3}}
                {"kind":"completion","data":{"storyInstanceId":"req","traceId":"req","requestMethod":"GET","routeTemplate":"/orders","requestUrl":"/orders","httpStatus":200,"startTime":100,"endTime":200}}
                """;
        assertThat(send("events",completion,"upload-test").statusCode()).isEqualTo(200);
        for(int i=0;i<120 && count("main","lens_applied_batch")<3;i++) Thread.sleep(50);
        assertThat(count("main","lens_applied_batch")).isEqualTo(3);
        assertThat(count("main","lens_execution")).isOne();
        assertThat(collector.getStorage().getTrace("req").getRecords()).hasSize(2);
        assertThat(storage.getDatabase().journalKeys(10)).isEmpty();
        assertThat(storage.getDatabase().list("ingest-dict",10)).isEmpty();
        assertThat(storage.getDatabase().list("events",10)).isEmpty();
        try(var db=java.sql.DriverManager.getConnection("jdbc:sqlite:"+dir.resolve("main.db"));
            var stmt=db.createStatement();var row=stmt.executeQuery("select event_count,completion from lens_execution")){
            assertThat(row.getInt(1)).isEqualTo(2);
            assertThat(row.getString(2)).contains("/orders").doesNotContain("callStack","demo.App","select 1");
        }
        try(var db=java.sql.DriverManager.getConnection("jdbc:sqlite:"+dir.resolve("events.db"));
            var stmt=db.createStatement();var row=stmt.executeQuery("select payload from lens_fact where kind=1")){
            assertThat(row.getString(1)).contains("callStack").doesNotContain("demo.App");
        }
        assertThat(count("main","lens_applied_batch where typeof(batch_id)='integer'")).isEqualTo(3);
        assertThat(count("main","lens_execution where typeof(execution_id)='integer'")).isOne();
        assertThat(count("events","lens_ingest_receipt where typeof(batch_key)='blob' and length(batch_key)=32 and length(digest)=32")).isEqualTo(3);
        assertThat(count("events","lens_fact where typeof(execution_id)='integer' and length(fact_key)=32")).isEqualTo(3);
        assertThat(count("events","""
                lens_dict_ref r join lens_dictionary d on d.id=r.dict_id
                join lens_ingest_receipt b on b.id=r.batch_id
                join lens_fact f on f.batch_id=b.id
                join lens_batch_work w on w.batch_id=b.id
                where typeof(r.batch_id)='integer' and typeof(r.dict_id)='integer'
                and typeof(d.hash_id)='blob' and length(d.hash_id)=32
                and json_type(f.payload,'$.callStack')='integer'
                and json_extract(f.payload,'$.callStack')=d.id
                """)).isEqualTo(2);
        assertThat(count("events","pragma_foreign_key_check")).isZero();

        // Conflicting fact under a fresh batch must roll back the newly allocated dictionary ID.
        String conflict=data.replace("Sequence\":1","Sequence\":4").replace("demo.App","demo.Other");
        assertThat(send("events",conflict,"upload-test").statusCode()).isEqualTo(409);
        assertThat(count("events","lens_dictionary")).isOne();
        assertThat(count("events","lens_ingest_receipt")).isEqualTo(3);
        var split=storage.getDatabase().split();
        long previousId;
        try(var db=java.sql.DriverManager.getConnection("jdbc:sqlite:"+dir.resolve("events.db"));
            var stmt=db.createStatement()) {
            try(var row=stmt.executeQuery("select max(batch_id) from lens_dict_ref")) {
                previousId=row.getLong(1);
            }
            for(int i=1;i<=2;i++) {
                stmt.executeUpdate("update lens_ingest_receipt set accepted_at="+(System.currentTimeMillis()-864000000L)
                        +" where id=(select min(batch_id) from lens_dict_ref)");
                split.maintain();
                assertThat(count("events","lens_dict_ref")).isEqualTo(2-i);
                assertThat(count("events","lens_dictionary")).isEqualTo(2-i);
                if(i==1) assertThat(split.load(Long.toString(previousId)).getEvents().get(0).getCallStack()).hasSize(1);
            }
            stmt.executeUpdate("update lens_ingest_receipt set accepted_at="+(System.currentTimeMillis()-864000000L));
            split.maintain();
            assertThat(count("events","lens_projection_work")).isZero();
            assertThat(count("events","lens_fact")).isZero();
        }
        assertThat(send("events",conflict.replace("\"one\"","\"four\""),"upload-test").statusCode()).isEqualTo(200);
        assertThat(count("events","lens_dictionary where id>1")).isOne();
        assertThat(count("events","lens_ingest_receipt where id>"+previousId)).isEqualTo(2);
        for(int i=0;i<120 && count("main","lens_applied_batch")<4;i++) Thread.sleep(50);
        assertThat(count("main","lens_applied_batch")).isEqualTo(4);
        assertThat(count("main","lens_execution where event_count=3")).isOne();
        collector.clear();
        assertThat(count("events","lens_dictionary")).isZero();
        assertThat(count("main","lens_execution")).isZero();
        assertThat(send("events",data,"upload-test").body()).contains("\"duplicateCount\":1");
        assertThat(count("events","lens_fact")).isZero();
    }

    private int count(String file,String table) throws Exception {
        try(var db=java.sql.DriverManager.getConnection("jdbc:sqlite:"+dir.resolve(file+".db"));
            var stmt=db.createStatement();var result=stmt.executeQuery("select count(*) from "+table)){
            return result.getInt(1);
        }
    }
}
