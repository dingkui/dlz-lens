package example;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.starter.config.LensClientAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 业务方法观测测试：验证按白名单采集嵌套方法时保留结果与异常。
 */
class BusinessMethodTest {
    static class Sink extends ClientCaptureRuntime {
        final List<CaptureRecord> records = new ArrayList<>();
        Sink() { super(new CaptureConfig()); }
        @Override public void collect(CaptureRecord record) { records.add(record); }
    }

    public static class Outer {
        private final Inner inner;
        public Outer(Inner inner) { this.inner = inner; }
        public String call(RuntimeException error) { return inner.fetch(error); }
        public void ignored() {}
    }

    public static class Inner {
        public String fetch(RuntimeException error) {
            if (error != null) throw error;
            return "secret";
        }
    }

    @Test void optInNestedMethodsKeepResultsAndExceptions() {
        try (Sink sink = new Sink()) {
            sink.start();
            ApplicationContextRunner runner = new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, LensClientAutoConfiguration.class))
                    .withBean("testSink", ClientCaptureRuntime.class, () -> sink, bean -> { bean.setPrimary(true); bean.setDestroyMethodName(""); })
                    .withBean(Outer.class).withBean(Inner.class)
                    .withPropertyValues("dlz.lens.enabled=true",
                            "dlz.lens.method.includes[0]=" + Outer.class.getName() + ".call",
                            "dlz.lens.method.includes[1]=" + Inner.class.getName() + ".*");
            runner.run(ctx -> {
                RuntimeTraceContext.bind(new RuntimeTraceContext());
                try { ctx.getBean(Outer.class).call(null); } finally { RuntimeTraceContext.unbind(); }
                assertTrue(sink.records.isEmpty());
            });
            runner.withPropertyValues("dlz.lens.method.enabled=true").run(ctx -> {
                Outer target = ctx.getBean(Outer.class);
                assertEquals("secret", target.call(null));
                assertTrue(sink.records.isEmpty());
                RuntimeTraceContext context = new RuntimeTraceContext();
                RuntimeTraceContext.bind(context);
                try {
                    target.ignored();
                    assertEquals("secret", target.call(null));
                    assertEquals(2, sink.records.size());
                    CaptureRecord child = sink.records.get(0), parent = sink.records.get(1);
                    assertEquals(ExecuteType.METHOD, child.getType());
                    assertEquals(parent.getId(), child.getMethodEventId());
                    assertNull(parent.getMethodEventId());
                    assertEquals(Inner.class.getName() + ".fetch", child.getSql());
                    IllegalStateException failure = new IllegalStateException("private");
                    assertSame(failure, assertThrows(IllegalStateException.class, () -> target.call(failure)));
                    assertEquals(4, sink.records.size());
                    assertFalse(sink.records.get(2).isSuccess());
                    assertNull(sink.records.get(2).getErrorMessage());
                    assertEquals(failure.getClass().getName(), sink.records.get(2).getErrorType());
                    assertNull(context.getMethodEventId());
                } finally { RuntimeTraceContext.unbind(); }
            });
        }
    }
}
