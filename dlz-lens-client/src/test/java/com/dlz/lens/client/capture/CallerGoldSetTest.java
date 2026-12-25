package com.dlz.lens.client.capture;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;

import java.util.Arrays;
import java.util.Collections;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 调用方解析黄金集测试：验证与代理深度无关的业务帧选择、未知框架栈不伪造业务来源、来源锚点的角色/来源/置信度/Provider 证据，以及嵌套 SqlContext 恢复外层 Mapper。
 */
class CallerGoldSetTest {
    static Stream<Arguments> proxyStacks() {
        return Stream.of(
                Arguments.of((Object) stack("com.dlz.lens.jdbc.Proxy", "execute", "example.OrderService", "create")),
                Arguments.of((Object) stack("org.springframework.aop.Framework", "invoke", "example.OrderService$$Proxy", "create",
                        "example.OrderService", "create")),
                Arguments.of((Object) stack("org.mybatis.MapperProxy", "invoke", "example.BaseOrderDao", "query")),
                Arguments.of((Object) stack("java.util.concurrent.FutureTask", "run", "example.AsyncOrderJob", "run")),
                Arguments.of((Object) stack("org.springframework.cglib.Proxy", "invoke", "example.OrderService$$Lambda$1", "run",
                        "example.OrderService", "load"))
        );
    }

    @ParameterizedTest
    @MethodSource("proxyStacks")
    void selectsFirstRealApplicationFrameIndependentOfProxyDepth(StackTraceElement[] stack) {
        CaptureConfig config = new CaptureConfig();
        config.setIncludePackages(Collections.singleton("example."));
        CallerInfo caller = new CallerResolver(config).resolveFromStack(stack, 99);
        assertNotNull(caller);
        assertTrue(caller.getClassName().startsWith("example."));
        assertFalse(caller.getClassName().contains("$$"));
    }

    @Test
    void unknownFrameworkStackDoesNotBecomeBusinessTruth() {
        CaptureConfig config = new CaptureConfig();
        config.setIncludePackages(Collections.singleton("example."));
        assertNull(new CallerResolver(config).resolveFromStack(
                stack("org.springframework.jdbc.Template", "query", "org.mybatis.MapperProxy", "invoke"), 0));
    }

    @Test
    void resolverProducesRoleProvenanceConfidenceAndProviderEvidence() {
        CaptureConfig config = new CaptureConfig();
        config.setIncludePackages(Collections.singleton("example."));
        CaptureRecord record = new CaptureRecord();
        record.setCaller(new CallerInfo("example.OrderService", "list", "OrderService.java", 42));
        record.setCallStack(Arrays.asList(
                StackFrame.fromStackTraceElement(new StackTraceElement("example.BaseDao", "query", "BaseDao.java", 18)),
                StackFrame.fromStackTraceElement(new StackTraceElement("example.OrderService", "list", "OrderService.java", 42))));
        MapperLocation mapper = new MapperLocation("example.OrderMapper.select");
        mapper.setMapperInterface("example.OrderMapper");
        mapper.setMapperMethod("select");
        mapper.setMapperMethodDescriptor("(I)Ljava/lang/String;");
        mapper.setProviderClass("example.OrderSqlProvider");
        mapper.setProviderMethod("selectSql");
        mapper.setDefinitionKind("PROVIDER");
        record.setMapperLocation(mapper);

        SourceAnchorSet anchors = new SourceAnchorResolver(config).resolve(record);
        assertNotNull(anchors.best(SourceAnchorRole.BUSINESS_ORIGIN));
        assertTrue(anchors.best(SourceAnchorRole.BUSINESS_ORIGIN).getConfidence() >= 0.9);
        assertNotNull(anchors.best(SourceAnchorRole.FRAMEWORK_OWNER));
        assertTrue(anchors.getAnchors().stream().anyMatch(anchor ->
                anchor.getRole() == SourceAnchorRole.EXECUTION_SITE
                        && "example.OrderSqlProvider".equals(anchor.getClassName())));
    }

    @Test
    void nestedSqlContextRestoresOuterMapper() {
        MapperLocation outer = new MapperLocation("outer");
        MapperLocation inner = new MapperLocation("inner");
        try (SqlContext.Scope ignored = SqlContext.push()) {
            SqlContext.setMapperLocation(outer);
            assertSame(outer, SqlContext.getMapperLocation());
            try (SqlContext.Scope nested = SqlContext.push()) {
                SqlContext.setMapperLocation(inner);
                assertSame(inner, SqlContext.getMapperLocation());
            }
            assertSame(outer, SqlContext.getMapperLocation());
        }
        assertNull(SqlContext.getMapperLocation());
        SqlContext.clear();
    }

    private static StackTraceElement[] stack(String... pairs) {
        StackTraceElement[] result = new StackTraceElement[pairs.length / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = new StackTraceElement(pairs[i * 2], pairs[i * 2 + 1], "Source.java", i + 1);
        }
        return result;
    }
}
