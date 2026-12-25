package com.dlz.lens.client.transport;

import com.dlz.lens.client.config.LensClientProperties;
import com.dlz.lens.protocol.model.EventRecord;
import com.dlz.lens.protocol.transport.EventBatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 行式分段投递测试：验证达到 1000 条记录时封口并正确恢复配额。
 */
class LineDeliveryTest {
    @TempDir Path dir;

    @Test void sealsAtOneThousandAndRestoresQuota() throws Exception {
        LensClientProperties p=new LensClientProperties();
        p.setPerformanceEnabled(true);
        p.setSpoolPath(dir.toString());
        p.setSpoolMaxFiles(2);
        assertThat(p.getTransportBatchSize()).isEqualTo(500);
        EventBatch b=new EventBatch();
        b.setBootId("one");
        for(int i=0;i<500;i++){
            EventRecord e=new EventRecord();e.setId("id-"+i);e.setSql("select\n1");
            b.getEvents().add(e);
        }
        try(LineDelivery line=new LineDelivery(p)){
            b.setBatchSequence(1);
            assertThat(line.append(b)).isTrue();
            b.setBatchSequence(2);
            assertThat(line.append(b)).isTrue();
            assertThat(line.occupied()).isEqualTo(1);
            try(java.util.stream.Stream<Path> files=Files.walk(dir)){
                Path file=files.filter(f->f.toString().endsWith(".ready")).findFirst().get();
                assertThat(Files.readAllLines(file)).hasSize(1002);
                assertThat(LineDelivery.parse(file)).extracting(EventBatch::getBatchSequence).containsExactly(1L,2L);
            }
            b.setBatchSequence(3);
            assertThat(line.append(b)).isTrue();
            assertThat(line.canCollect()).isFalse();
        }
        try(LineDelivery again=new LineDelivery(p)){
            assertThat(again.occupied()).isEqualTo(2);
            assertThat(again.append(b)).isFalse();
        }
    }
}
