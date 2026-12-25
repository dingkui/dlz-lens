package com.dlz.lens.starter.web;

import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.client.context.TraceCompletions;
import com.dlz.lens.protocol.transport.TraceCompletion;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 业务结果回调测试：验证业务失败与 HTTP 状态分离，并支持 Bean 形式与损坏 getter 的容错。
 */
class BusinessResultAdviceTest {
    private TraceCompletion capture(Object body, int status) {
        RuntimeTraceContext ctx = new RuntimeTraceContext();
        RuntimeTraceContext.bind(ctx);
        try {
            assertSame(body, new BusinessResultAdvice("200").beforeBodyWrite(
                    body, null, MediaType.APPLICATION_JSON, null, null, null));
            return TraceCompletions.from(ctx, status, null, "/test", null);
        } finally {
            RuntimeTraceContext.unbind();
        }
    }

    @Test void separatesBusinessFailureFromHttpStatus() {
        Map<String, Object> result = new HashMap<>();
        result.put("code", 400);
        assertNull(capture(result, 200).getErrorType());
        result.put("message", "sensitive");
        TraceCompletion failed = capture(result, 200);
        assertEquals(200, failed.getHttpStatus());
        assertEquals("BusinessFailure", failed.getErrorType());
        assertEquals("code=400", failed.getErrorMessage());
        assertNull(capture(result, 401).getErrorType());
        result.put("code", "200");
        assertNull(capture(result, 200).getErrorType());
        result.put("success", false);
        assertEquals("success=false", capture(result, 200).getErrorMessage());
    }

    @Test void handlesBeanAndIgnoresBrokenGetter() {
        assertEquals("BusinessFailure", capture(new Result(), 200).getErrorType());
        assertNull(capture(new Result() {
            @Override public boolean isSuccess() { throw new IllegalStateException(); }
        }, 200).getErrorType());
    }

    public static class Result {
        public int getCode() { return 400; }
        public boolean isSuccess() { return false; }
    }
}
