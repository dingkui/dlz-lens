package com.dlz.demo.config;

import feign.Client;
import okhttp3.OkHttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * HTTP 客户端 Bean 定义 - 演示 OkHttp / WebClient / Feign 三种客户端采集
 * <p>这些 Bean 会被 dlz-lens-http 自动包装（OkHttpClientBeanPostProcessor / WebClientCustomizer / FeignClientBeanPostProcessor）。</p>
 */
@Configuration
public class HttpClientConfig {

    @Bean
    public OkHttpClient okHttpClient() {
        return new OkHttpClient();
    }

    @Bean
    public WebClient webClient(WebClient.Builder builder) {
        return builder.baseUrl("http://localhost:8081").build();
    }

    /** 纯 Feign 场景：feign.Client Bean 会被 FeignClientBeanPostProcessor 自动包裹 */
    @Bean
    public Client feignClient() {
        return new Client.Default(null, null);
    }
}
