package com.dlz.lens.benchmark;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import org.openjdk.jmh.annotations.*;
import java.util.concurrent.TimeUnit;
@BenchmarkMode(Mode.AverageTime) @OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations=3,time=1) @Measurement(iterations=5,time=1) @Fork(1) @State(Scope.Thread)
public class LensBenchmarks {
    private ClientCaptureRuntime runtime;
    @Setup public void setup(){CaptureConfig c=new CaptureConfig();runtime=new ClientCaptureRuntime(c);RuntimeTraceContext.bind(new RuntimeTraceContext("benchmark"));}
    @TearDown public void close(){RuntimeTraceContext.unbind();runtime.close();}
    @Benchmark public CaptureRecord captureRecordAndRealCaller(){return runtime.newRecord(ExecuteType.SELECT,"select id from orders where id = ?");}
}
