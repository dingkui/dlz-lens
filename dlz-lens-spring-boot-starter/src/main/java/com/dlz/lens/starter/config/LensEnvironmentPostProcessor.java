package com.dlz.lens.starter.config;

import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring 环境后处理器（通过 spring.factories 发现）：在应用配置加载后追加低优先级便利默认值。
 *
 * <p>规则：</p>
 * <ul>
 * <li>若配置了 server-url 且未显式关闭，校验并规范化端点；非法 URL 直接以最高优先级设置 {@code dlz.lens.enabled=false} 并告警（不回显可能含凭据的原值），保证业务启动继续；</li>
 * <li>缺失时以最低优先级补充 {@code dlz.lens.enabled=true}、app-name（取 spring.application.name）、build-version（取 info.build.version 或 META-INF/build-info.properties）。</li>
 * </ul>
 */
@Slf4j
public final class LensEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    private static final String PREFIX = "dlz.lens.";
    @Override public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }
    @Override public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        String url = env.getProperty(PREFIX + "server-url");
        if (text(url) && !"false".equalsIgnoreCase(env.getProperty(PREFIX + "enabled"))) {
            try { endpoint(url); }
            catch (IllegalArgumentException invalid) {
                log.warn("[dlz-lens] invalid server-url; capture disabled, business startup continues");
                Map<String, Object> disabled = new LinkedHashMap<>();
                disabled.put(PREFIX + "enabled", false);
                env.getPropertySources().addFirst(new MapPropertySource("dlzLensInvalidConfiguration", disabled));
                return;
            }
            put(env, defaults, "enabled", true);
        }
        put(env, defaults, "app-name", env.getProperty("spring.application.name"));
        String version = env.getProperty("info.build.version");
        if (!text(version)) {
            try {
                ClassPathResource resource = new ClassPathResource("META-INF/build-info.properties");
                if (resource.exists()) version = PropertiesLoaderUtils.loadProperties(resource).getProperty("build.version");
            } catch (java.io.IOException ignored) { /* Explicit version and core fallback remain available. */ }
        }
        put(env, defaults, "build-version", version);
        env.getPropertySources().addLast(new MapPropertySource("dlzLensConvenienceDefaults", defaults));
    }
    private static void put(ConfigurableEnvironment env, Map<String, Object> values, String key, Object value) {
        if (value != null && !env.containsProperty(PREFIX + key)) values.put(PREFIX + key, value);
    }
    private static boolean text(String value) { return value != null && !value.trim().isEmpty(); }
    static String endpoint(String value) {
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException();
            String path = uri.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) path = "/lens";
            else path = path.replaceAll("/+$", "");
            if (path.matches(".*/api(?:/.*)?") || path.contains("..")) throw new IllegalArgumentException();
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), path + "/api/ingest/v1/events", null, null).toASCIIString();
        } catch (Exception invalid) {
            throw new IllegalArgumentException("dlz.lens.server-url must be an HTTP(S) Console base URL without credentials, query, fragment or /api path");
        }
    }
}
