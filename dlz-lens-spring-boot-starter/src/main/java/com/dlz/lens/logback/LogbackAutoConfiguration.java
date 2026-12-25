package com.dlz.lens.logback;

import ch.qos.logback.classic.LoggerContext;
import com.dlz.lens.protocol.plugin.CaptureService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Logback 自动配置：满足能力探测且存在 CaptureService Bean 时，注册 {@link LensLogbackLifecycle}（缺失时创建）并启用 {@link LensLogbackProperties} 绑定。
 */
@Configuration
@org.springframework.context.annotation.Conditional(com.dlz.lens.starter.integration.CaptureConditions.Logback.class)
@ConditionalOnBean(CaptureService.class)
@EnableConfigurationProperties(LensLogbackProperties.class)
@org.springframework.context.annotation.Import(com.dlz.lens.starter.integration.CaptureRegistryAutoConfiguration.class)
public class LogbackAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public LensLogbackLifecycle dlzLensLogbackLifecycle(CaptureService collector,
                                                        LensLogbackProperties properties, com.dlz.lens.starter.integration.CaptureIntegrationRegistry integrations) {
        return new LensLogbackLifecycle(collector, properties, integrations);
    }
}
