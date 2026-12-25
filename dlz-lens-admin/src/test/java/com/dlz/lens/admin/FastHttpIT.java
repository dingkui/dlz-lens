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
        "server.address=127.0.0.1","dlz.lens.performance-enabled=true","dlz.lens.ingestion-token=upload-test"})
/**
 * 高性能接收 HTTP 集成测试：验证性能模式下 JSONL/文件接管、确认回执、持久化与重复批次幂等处理。
 */
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class FastHttpIT {
    @TempDir static Path dir;
    @LocalServerPort int port;
    @Autowired EvidencePersistence storage;
    @Autowired com.dlz.lens.admin.ingestion.AdminEventProcessor processor;
    @AfterEach void drain() throws Exception {
        storage.close();
        processor.getStoryEngine().close();
    }
    @DynamicPropertySource static void props(DynamicPropertyRegistry r){
        r.add("dlz.lens.storage.mode",()->"legacy");
        r.add("dlz.lens.storage.path",()->dir.resolve("main.db").toString());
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
                {"kind":"event","data":{"id":"one","type":"SELECT","sql":"select 1","callStack":[{"className":"demo.App","methodName":"run","lineNumber":55}]}}
                """;
        assertThat(send("files",data,"bad").statusCode()).isEqualTo(401);
        assertThat(send("events"," ".repeat(10485761),"upload-test").statusCode()).isEqualTo(413);
        assertThat(send("events",data.replace("count\":1","count\":2"),"upload-test").statusCode()).isEqualTo(400);
        var ack=send("events",data,"upload-test");
        assertThat(ack.statusCode()).as(ack.body()).isEqualTo(200);
        assertThat(ack.body()).contains("\"durable\":true");
        assertThat(send("events",data,"upload-test").body()).contains("\"duplicateCount\":1");
        String next=data.replace("Sequence\":1","Sequence\":2").replace("\"one\"","\"two\"");
        assertThat(send("files",data+next,"upload-test").statusCode()).isEqualTo(200);
        for(int i=0;i<100 && storage.getDatabase().journalKeys(10).size()<2;i++)Thread.sleep(50);
        assertThat(storage.getDatabase().journalKeys(10)).hasSize(2);
        assertThat(storage.getDatabase().list("ingest-dict",10)).hasSize(1);
    }
}
