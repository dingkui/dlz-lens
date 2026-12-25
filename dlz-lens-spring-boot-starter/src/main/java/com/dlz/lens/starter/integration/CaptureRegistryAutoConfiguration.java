package com.dlz.lens.starter.integration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 集成状态注册表自动配置：在 {@code dlz.lens.enabled=true} 时注册单例 {@link CaptureIntegrationRegistry}；独立适配器与两个 Starter（含非 Web 应用）共用。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
public class CaptureRegistryAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public static CaptureIntegrationRegistry dlzCaptureIntegrationRegistry(Environment environment) {
        return new CaptureIntegrationRegistry(environment, Thread.currentThread().getContextClassLoader());
    }
}
