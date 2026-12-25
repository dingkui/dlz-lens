package com.dlz.lens.admin.ingestion;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

/**
 * 高性能接收测试：验证有界读取类型化行并拒绝截断数据。
 */
class FastIngestionTest {
    @Test void readsBoundedTypedRowsAndRejectsTruncation() throws Exception {
        var head="""
                {"kind":"batch","count":2,"data":{"buildIdentity":{"appName":"demo","buildId":"test"},"bootId":"boot","instanceId":"inst","batchSequence":1}}
                {"kind":"event","data":{"id":"1","sql":"a\\nb"}}
                """;
        assertThatThrownBy(()->FastIngestion.lines(new BufferedReader(new StringReader(head))))
                .isInstanceOf(EOFException.class);
        var bytes=(head+"{\"kind\":\"completion\",\"data\":{\"storyInstanceId\":\"s\"}}\n").getBytes(StandardCharsets.UTF_8);
        var b=FastIngestion.lines(FastIngestion.reader(new ByteArrayInputStream(bytes)));
        assertThat(b.count()).isEqualTo(2);
        var restored=PackedBatch.decode(b.payload(),null);
        assertThat(restored.getCompletions()).hasSize(1);
        assertThat(restored.getEvents().get(0).getSql()).isEqualTo("a\nb");
    }
}
