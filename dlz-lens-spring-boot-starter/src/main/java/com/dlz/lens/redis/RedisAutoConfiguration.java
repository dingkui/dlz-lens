package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.starter.integration.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
@org.springframework.context.annotation.Import(com.dlz.lens.starter.integration.CaptureRegistryAutoConfiguration.class)
public class RedisAutoConfiguration {
    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.SpringDataRedis.class)
    static class SpringDataConfiguration {
        @Bean public static org.springframework.beans.factory.config.BeanPostProcessor dlzRedisConnectionFactoryBeanPostProcessor(ObjectProvider<CaptureService> collectors, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("redis.spring-data", integrations, () -> new RedisConnectionFactoryBeanPostProcessor(collectors));
        }
    }
    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.Lettuce.class)
    static class LettuceConfiguration {
        @Bean public static org.springframework.beans.factory.config.BeanPostProcessor dlzLettuceConnectionBeanPostProcessor(ObjectProvider<CaptureService> collectors, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("redis.lettuce", integrations, () -> new LettuceConnectionBeanPostProcessor(collectors));
        }
    }
}
