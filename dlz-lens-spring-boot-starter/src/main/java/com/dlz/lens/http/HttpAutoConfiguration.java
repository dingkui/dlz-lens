package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.starter.integration.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * HTTP 采集自动装配：在 {@code dlz.lens.enabled=true} 时按类路径条件分别装配 RestTemplate、OkHttp、WebClient、Feign 的采集包装。
 *
 * <p>RestTemplate/OkHttp/Feign 通过带保护的 BeanPostProcessor 包装；WebClient 通过 WebClientCustomizer 追加 {@link LensExchangeFilterFunction}（幂等检查避免重复），安装结果上报集成注册表。</p>
 */
@Configuration
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
@org.springframework.context.annotation.Import(com.dlz.lens.starter.integration.CaptureRegistryAutoConfiguration.class)
public class HttpAutoConfiguration {

    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.RestTemplate.class)
    static class RestTemplateConfiguration {
        @Bean
        public static org.springframework.beans.factory.config.BeanPostProcessor dlzRestTemplateBeanPostProcessor(ObjectProvider<CaptureService> collectorProvider, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("http.rest-template", integrations, () -> new RestTemplateBeanPostProcessor(collectorProvider));
        }
    }

    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.OkHttp.class)
    static class OkHttpConfiguration {
        @Bean
        public static org.springframework.beans.factory.config.BeanPostProcessor dlzOkHttpClientBeanPostProcessor(ObjectProvider<CaptureService> collectorProvider, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("http.okhttp", integrations, () -> new OkHttpClientBeanPostProcessor(collectorProvider));
        }
    }

    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.WebClient.class)
    static class WebClientConfiguration {
        @Bean
        public WebClientCustomizer dlzWebClientCustomizer(ObjectProvider<CaptureService> collectorProvider, CaptureIntegrationRegistry integrations) {
            return builder -> {
                try {
                    builder.filters(filters -> {
                        if (filters.stream().noneMatch(f -> f instanceof LensExchangeFilterFunction))
                            filters.add(new LensExchangeFilterFunction(collectorProvider));
                    });
                    integrations.installed("http.webclient");
                } catch (RuntimeException | LinkageError failure) { integrations.degraded("http.webclient"); }
            };
        }
    }

    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.Feign.class)
    static class FeignConfiguration {
        @Bean
        public static org.springframework.beans.factory.config.BeanPostProcessor dlzFeignClientBeanPostProcessor(ObjectProvider<CaptureService> collectorProvider, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("http.feign", integrations, () -> new FeignClientBeanPostProcessor(collectorProvider));
        }
    }
}
