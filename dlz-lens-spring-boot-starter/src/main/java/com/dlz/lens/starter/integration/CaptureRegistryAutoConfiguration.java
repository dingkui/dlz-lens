package com.dlz.lens.starter.integration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Shared by standalone adapters and both starters, including non-web applications. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
public class CaptureRegistryAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public static CaptureIntegrationRegistry dlzCaptureIntegrationRegistry(Environment environment) {
        return new CaptureIntegrationRegistry(environment, Thread.currentThread().getContextClassLoader());
    }
}
