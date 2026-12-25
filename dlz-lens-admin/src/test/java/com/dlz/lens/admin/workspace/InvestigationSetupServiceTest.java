package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.admin.model.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 调查准备服务测试：验证 Admin 检查说明接收端角色但不声称拥有业务插件或 MCP 连接、有业务数据源但无 SQL 仍为等待且不返回路径、仅报告已观测调用方与来源位置并保留存储失败信号。
 */
class InvestigationSetupServiceTest {
    @Test void adminChecksExplainReceiverRoleWithoutClaimingBusinessPluginsOrMcpConnection() {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        LensAdminProperties p = new LensAdminProperties(); p.setIngestionEnabled(true);
        p.setIngestionToken("private-ingestion"); p.setPassword("private-password");
        try {
            Map<String, Object> result = new InvestigationSetupService(collector, p, null).describe();
            assertThat(check(result, "capture").get("label")).isEqualTo("远程接收");
            assertThat(check(result, "delivery").get("state")).isEqualTo("WAITING");
            assertThat(check(result, "web").get("state")).isEqualTo("WAITING");
            assertThat(check(result, "mcp").get("state")).isEqualTo("WAITING");
            assertThat(((Map<?, ?>) result.get("effectiveConfiguration")).get("role")).isEqualTo("ADMIN_RECEIVER");
            assertThat(result.toString()).doesNotContain("private-ingestion", "private-password");
        } finally { collector.stop(); }
    }
    @Test void absenceOfSqlIsWaitingEvenWithARegisteredBusinessDataSourceAndNoPathsAreReturned() throws Exception {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        try {
            collector.start();
            LensAdminProperties properties = new LensAdminProperties(); properties.getStorage().setEnabled(false);
            properties.getStorage().setPassword("connection-private");
            DefaultListableBeanFactory beans = new DefaultListableBeanFactory(); beans.registerSingleton("business", new DriverManagerDataSource());
            InvestigationSetupService setup = new InvestigationSetupService(collector, properties, beans);
            Map<String, Object> result = setup.describe();
            assertThat(check(result, "sql").get("state")).isEqualTo("WAITING");
            assertThat(check(result, "sql").get("detail").toString()).contains("尚不能确定");
            assertThat(check(result, "storage").get("state")).isEqualTo("DISABLED");
            assertThat((Map<?, ?>) result.get("drivers")).isEmpty();
            assertThat(String.valueOf(result)).doesNotContain("D:\\private", "connection-private");
            assertThat(result.get("recentRequestId")).isNull();
        } finally { collector.stop(); }
    }

    @Test void reportsOnlyObservedCallerAndSourceLocationsAndPreservesStorageFailureSignal() {
        AdminEventProcessor collector = new AdminEventProcessor(new AdminProcessingConfig());
        try {
            SqlRecord record = new SqlRecord(); record.setType(ExecuteType.SELECT); record.setOperationType("SELECT");
            record.setSql("select id from orders"); record.setStoryInstanceId("recent"); record.setTraceId("recent");
            SourceAnchor anchor = new SourceAnchor(); anchor.setClassName("demo.Service"); anchor.setMethodName("read");
            anchor.setFileName("Service.java"); anchor.setLineNumber(30); anchor.setConfidence(1); record.setSourceAnchors(SourceAnchorSet.empty()); record.getSourceAnchors().add(anchor);
            collector.getStorage().record(record); collector.getStorage().completeTrace("recent", "/orders", "GET", 10, 20, 10, 200, null, null);
            collector.setStorageDiagnostics(() -> { Map<String, Object> diagnostic = new HashMap<>(); diagnostic.put("enabled", true);
                diagnostic.put("dialect", "sqlite"); diagnostic.put("writeFailures", 2L); diagnostic.put("jdbcUrl", "jdbc:sqlite:D:\\private\\db"); return diagnostic; });
            Map<String, Object> result = new InvestigationSetupService(collector, new LensAdminProperties(), null).describe();
            assertThat(check(result, "sql").get("state")).isEqualTo("READY");
            assertThat(check(result, "caller").get("state")).isEqualTo("READY");
            assertThat(check(result, "source").get("state")).isEqualTo("READY");
            assertThat(check(result, "storage").get("state")).isEqualTo("WARNING");
            assertThat(result.get("recentRequestId")).isEqualTo("recent");
            assertThat(String.valueOf(result)).doesNotContain("jdbc:sqlite", "D:\\private");
        } finally { collector.stop(); }
    }
    @SuppressWarnings("unchecked") private Map<String, Object> check(Map<String, Object> result, String key) {
        return ((List<Map<String, Object>>) result.get("checks")).stream().filter(c -> key.equals(c.get("key"))).findFirst().get();
    }
}
