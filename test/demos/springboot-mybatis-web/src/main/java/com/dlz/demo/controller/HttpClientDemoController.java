package com.dlz.demo.controller;

import com.dlz.demo.api.FeignDemoApi;
import feign.Feign;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP 客户端扩展演示：OkHttp / WebClient / Feign
 * <p>三种客户端都会被 dlz-lens-http 自动采集，与 RestTemplate 同屏展示。</p>
 */
@RestController
@RequestMapping("/api/demo")
public class HttpClientDemoController {

    private final OkHttpClient okHttpClient;
    private final WebClient webClient;
    private final FeignDemoApi feignDemoApi;

    public HttpClientDemoController(OkHttpClient okHttpClient, WebClient webClient,
                                    feign.Client feignClient) {
        this.okHttpClient = okHttpClient;
        this.webClient = webClient;
        this.feignDemoApi = Feign.builder()
                .client(feignClient)
                .target(FeignDemoApi.class, "http://localhost:8081");
    }

    /** OkHttp 演示：GET /api/users */
    @GetMapping("/http-okhttp")
    public Map<String, Object> okHttpDemo() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        Request request = new Request.Builder()
                .url("http://localhost:8081/api/users")
                .build();
        try (Response response = okHttpClient.newCall(request).execute()) {
            result.put("status", response.code());
            result.put("body", response.body() != null ? response.body().string() : null);
        }
        return result;
    }

    /** WebClient 演示：GET /api/users */
    @GetMapping("/http-webclient")
    public Map<String, Object> webClientDemo() {
        Map<String, Object> result = new LinkedHashMap<>();
        String body = webClient.get()
                .uri("/api/users")
                .retrieve()
                .bodyToMono(String.class)
                .block();
        result.put("body", body);
        return result;
    }

    /** Feign 演示：GET /api/users/1 */
    @GetMapping("/http-feign")
    public Map<String, Object> feignDemo() {
        Map<String, Object> result = new LinkedHashMap<>();
        String body = feignDemoApi.getUser(1L);
        result.put("body", body);
        return result;
    }
}
