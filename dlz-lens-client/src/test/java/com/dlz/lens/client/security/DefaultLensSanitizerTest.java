package com.dlz.lens.client.security;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.model.HttpDetails;
import com.dlz.lens.protocol.model.ExceptionDetail;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 默认脱敏器测试：验证 SQL 采集默认值和显式关闭行为、非 SQL 来源只保留诊断形状、异常图保留 cause/suppressed/栈帧但脱敏值、环与超长异常链有界、HTTP 元数据不包含认证/Cookie/URL 凭据、引号包裹的凭据赋值与 Bearer 消息被清理、独立认证方案和仅用户名 URL 凭据被清理。
 */
class DefaultLensSanitizerTest {

    @Test
    void sqlBindingsAndInlineConstantsAreRetainedByDefault() {
        CaptureRecord record = new CaptureRecord();
        record.setType(ExecuteType.UPDATE);
        record.setSql("update sku set stock=stock-1 where id=? and state='OPEN'");
        record.setParamArray(new Object[]{42L});
        new DefaultLensSanitizer(new CaptureConfig()).sanitize(record);
        assertEquals("update sku set stock=stock-1 where id=? and state='OPEN'", record.getSql());
        assertEquals("Long", record.getParameters().get(0).getType());
        assertEquals("42", record.getParameters().get(0).getValue());
        assertNull(record.getParamArray());
        assertNull(record.getBoundSql());
    }

    @Test
    void explicitMaskingRemovesParametersAndLiteralsBeforeQueueing() {
        CaptureConfig config = new CaptureConfig();
        config.setCaptureParameters(false);
        config.setMaskSqlLiterals(true);
        DefaultLensSanitizer sanitizer = new DefaultLensSanitizer(config);
        CaptureRecord record = new CaptureRecord();
        record.setType(ExecuteType.SELECT);
        record.setSql("select * from users where password='s3cr3t' and id=42");
        record.setBoundSql("select * from users where password='s3cr3t'");
        record.setRequestUrl("/users?token=s3cr3t&name=alice");
        record.setErrorMessage("password=s3cr3t token:abc123");
        record.setParamArray(new Object[]{42, "s3cr3t"});

        sanitizer.sanitize(record);

        assertFalse(record.getSql().contains("s3cr3t"));
        assertFalse(record.getSql().contains("42"));
        assertEquals("/users?token=[masked]&name=[masked]", record.getRequestUrl());
        assertNull(record.getBoundSql());
        assertNull(record.getParamArray());
        assertEquals(2, record.getParameters().size());
        assertTrue(record.getParameters().stream().allMatch(p -> "[masked]".equals(p.getValue())));
        assertFalse(record.getErrorMessage().contains("s3cr3t"));
        assertFalse(record.getErrorMessage().contains("abc123"));
    }

    @Test
    void nonSqlSourcesKeepOnlyDiagnosticShape() {
        DefaultLensSanitizer sanitizer = new DefaultLensSanitizer(new CaptureConfig());

        CaptureRecord redis = new CaptureRecord();
        redis.setType(ExecuteType.REDIS);
        redis.setSql("SET session:123 bearer-secret");
        sanitizer.sanitize(redis);
        assertEquals("SET [masked]", redis.getSql());

        CaptureRecord mq = new CaptureRecord();
        mq.setType(ExecuteType.MQ);
        mq.setSql("orders {\"card\":\"4111111111111111\"}");
        sanitizer.sanitize(mq);
        assertEquals("orders [masked]", mq.getSql());
    }

    @Test
    void exceptionGraphPreservesCausesSuppressedAndFramesButRedactsValues() {
        IllegalStateException cause = new IllegalStateException("Authorization: Bearer very-secret password=hidden");
        IOException root = new IOException("failed https://user:pass@example.test/api?token=secret", cause);
        root.addSuppressed(new IOException("token=another-secret"));
        StackTraceElement[] stack = new StackTraceElement[100];
        for (int i = 0; i < stack.length; i++) stack[i] = new StackTraceElement("sample.OrderService", "load", "OrderService.java", i + 1);
        cause.setStackTrace(stack);
        CaptureRecord record = new CaptureRecord();
        record.markFailed(root);
        CaptureConfig config = new CaptureConfig();
        config.setMaxStackFrames(3);
        new DefaultLensSanitizer(config).sanitize(record);

        assertEquals(3, record.getExceptionDetails().size());
        ExceptionDetail detail = record.getExceptionDetails().get(1);
        assertEquals("cause", detail.getRelation());
        assertEquals(0, detail.getParentIndex());
        assertEquals(IllegalStateException.class.getName(), detail.getType());
        assertEquals(3, detail.getStack().size());
        assertEquals(1, detail.getStack().get(0).getLineNumber());
        assertTrue(record.isExceptionTruncated());
        assertEquals("suppressed", record.getExceptionDetails().get(2).getRelation());
        assertFalse(detail.getMessage().contains("very-secret"));
        assertFalse(detail.getMessage().contains("hidden"));
        assertFalse(record.getErrorMessage().contains("user:pass"));
        assertFalse(record.getErrorMessage().contains("token=secret"));
        assertTrue(cause.getMessage().contains("very-secret"), "The business exception remains untouched");
    }

    @Test
    void cyclicAndLongExceptionChainsAreBounded() {
        IOException first = new IOException("first");
        IOException second = new IOException("second");
        first.initCause(second);
        second.initCause(first);
        CaptureRecord cycle = new CaptureRecord();
        cycle.markFailed(first);
        assertEquals(2, cycle.getExceptionDetails().size());
        assertTrue(cycle.isExceptionTruncated());
        Throwable chain = null;
        for (int i = 0; i < 100; i++) chain = new IOException("layer" + i, chain);
        CaptureRecord longChain = new CaptureRecord();
        longChain.markFailed(chain);
        assertEquals(8, longChain.getExceptionDetails().size());
        assertTrue(longChain.isExceptionTruncated());
    }

    @Test
    void httpMetadataDoesNotAdmitAuthCookiesOrUrlCredentials() {
        HttpDetails http = new HttpDetails();
        http.setUrl("https://alice:secret@example.test/a?token=abc#private");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer very-secret");
        headers.put("Cookie", "session=private");
        headers.put("Set-Cookie", "session=private");
        headers.put("Content-Type", "application/json");
        headers.put("Content-Length", "24");
        http.setRequestHeaders(headers);
        http.setResponseHeaders(headers);
        CaptureRecord record = new CaptureRecord();
        record.setHttpDetails(http);
        new DefaultLensSanitizer(new CaptureConfig()).sanitize(record);
        assertEquals(2, http.getRequestHeaders().size());
        assertEquals(2, http.getResponseHeaders().size());
        assertEquals("application/json", http.getRequestHeaders().get("content-type"));
        assertFalse(http.getUrl().contains("secret"));
        assertFalse(http.getUrl().contains("abc"));
        assertFalse(http.getUrl().contains("private"));
    }

    @Test
    void quotedCredentialAssignmentsAndBearerMessagesAreRedacted() {
        DefaultLensSanitizer sanitizer = new DefaultLensSanitizer(new CaptureConfig());
        String safe = sanitizer.sanitizeErrorMessage("{\"password\":\"with spaces\",'token':'sensitive'} Cookie: session-value Authorization=Bearer top-secret");
        assertFalse(safe.contains("with spaces"));
        assertFalse(safe.contains("sensitive"));
        assertFalse(safe.contains("session-value"));
        assertFalse(safe.contains("top-secret"));
    }

    @Test
    void standaloneAuthorizationSchemesAndUsernameOnlyUrlCredentialsAreRedacted() {
        DefaultLensSanitizer sanitizer = new DefaultLensSanitizer(new CaptureConfig());
        String safe = sanitizer.sanitizeMetadata("Denied Bearer unprefixed-secret; retry Basic dXNlcjpzZWNyZXQ= at https://api-secret@example.test/a", 4000);
        assertFalse(safe.contains("unprefixed-secret"));
        assertFalse(safe.contains("dXNlcjpzZWNyZXQ="));
        assertFalse(safe.contains("api-secret"));
        assertTrue(safe.contains("Bearer [masked]"));
        assertTrue(safe.contains("Basic [masked]"));
    }
}
