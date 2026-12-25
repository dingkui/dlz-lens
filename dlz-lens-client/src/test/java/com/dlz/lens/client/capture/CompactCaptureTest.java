package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.transport.EventTransport;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.transport.TraceCompletion;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 精简采集测试：验证确认仅空结果阻塞 Redis 等待会被聚合，且真实异常保持原样。
 */
class CompactCaptureTest {
    @Test void confirmedIdleOnlyAndRealExceptionPreserved() {
        CaptureConfig cfg=new CaptureConfig();
        cfg.setPerformanceEnabled(true);
        cfg.setStackFilterEnabled(true);
        List<EventRecord> sent=new ArrayList<>();
        try(ClientCaptureRuntime client=new ClientCaptureRuntime(cfg)){
            client.setRemoteEventTransport(new EventTransport(){
                public void publish(EventRecord event){sent.add(event);}
                public void complete(TraceCompletion c){}
            });
            client.start();
            for(int i=0;i<4;i++){
                CaptureRecord e=client.newRecord(ExecuteType.REDIS,"BLPOP");
                e.setCaller(new CallerInfo("sample.Consumer","listen","Consumer.java",5));
                e.setOperationType("BLPOP");
                e.setCostMs(2000);
                e.setSuccess(true);
                e.addTag("REDIS_WAIT_MS=2000");
                if(i<2)e.addTag("REDIS_NULL_RESULT");
                if(i==3)e.markFailed(new RuntimeException("test",new IllegalArgumentException("cause")));
                client.collect(e);
            }
        }
        assertThat(sent).hasSize(3);
        assertThat(sent.get(2).getTags()).contains("REDIS_IDLE_COUNT=2","REDIS_IDLE_TOTAL_MS=4000");
        assertThat(sent.get(1).getExceptionDetails()).hasSize(2);
        assertThat(sent.get(1).getTags()).contains("STACK_FILTER_V1");
    }
}
