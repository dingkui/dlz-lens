package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.admin.config.LensAdminIngestionEnabledCondition;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.web.AdminWebConfiguration;

import jakarta.annotation.PreDestroy;

import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Admin 接收运行时配置：为未部署应用侧 Agent 的独立 Server 创建内置采集运行时（collector）并在销毁时关闭。
 */
@Configuration
@AutoConfigureBefore(AdminWebConfiguration.class)
@org.springframework.context.annotation.Conditional(LensAdminIngestionEnabledCondition.class)
@EnableConfigurationProperties(LensAdminProperties.class)
public class AdminIngestionConfiguration {
    private AdminEventProcessor collector;

    @Bean
    @ConditionalOnMissingBean(AdminEventProcessor.class)
    public AdminEventProcessor dlzServerIngestionCollector(LensAdminProperties properties) {
        AdminProcessingConfig config = new AdminProcessingConfig();
        config.setEnabled(true);
        config.setAppName(properties.getAppName());
        config.setBuildVersion(properties.getBuildVersion());
        config.setStoryEnabled(properties.isStoryEnabled());
        config.setMaxRecords(properties.getMaxRecords());
        config.setMaxTraces(properties.getMaxTraces());

        config.setSlowSqlThresholdMs(properties.getSlowSqlThresholdMs());
        config.setNPlusOneThreshold(properties.getNPlusOneThreshold());
        config.setLargeTxDurationMs(properties.getLargeTxDurationMs());
        config.setLargeTxStatementCount(properties.getLargeTxStatementCount());
        config.setMaxStoryTypes(properties.getMaxStoryTypes());

        collector = new AdminEventProcessor(config);
        collector.start();
        return collector;
    }

    @PreDestroy
    public void destroy() {
        if (collector != null) collector.stop();
    }
}
