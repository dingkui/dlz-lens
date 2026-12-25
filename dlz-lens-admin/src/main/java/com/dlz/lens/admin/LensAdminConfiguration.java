package com.dlz.lens.admin;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.security.DefaultCredential;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Admin 全局 Spring 配置：启用配置属性绑定，注册默认凭据告警（检测打包 YAML 默认密码/令牌并告警）、启动前访问策略校验（必须启用持久化、用户名/密码/接收令牌非空、禁止不安全本地模式、路径必须为绝对路径）与首页重定向。
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LensAdminProperties.class)
public class LensAdminConfiguration {

    @Bean
    ApplicationListener<ApplicationReadyEvent> lensCredentialWarning(
            LensAdminProperties properties, @Value("${dlz.lens.mcp.read-token:}") String mcpToken) {
        return event -> warnOnPackagedCredentials(properties, mcpToken);
    }

    static void warnOnPackagedCredentials(LensAdminProperties properties, String mcpToken) {
        DefaultCredential.PASSWORD.warnIfDefault(log, properties.getPassword());
        DefaultCredential.INGESTION.warnIfDefault(log, properties.getIngestionToken());
        DefaultCredential.MCP_READ.warnIfDefault(log, mcpToken);
    }

    @Bean
    InitializingBean lensAdminAccessPolicy(LensAdminProperties properties) {
        return () -> {
            if (!properties.getStorage().isEnabled()) throw new IllegalStateException("Admin ingestion requires persistent storage");
            requireText(properties.getUsername(), "DLZ_LENS_USERNAME / dlz.lens.username");
            requireText(properties.getPassword(), "DLZ_LENS_PASSWORD / dlz.lens.password");
            requireText(properties.getIngestionToken(), "DLZ_LENS_TOKEN / dlz.lens.ingestion-token");
            if (properties.isInsecureLocalMode()) {
                throw new IllegalStateException("dlz-lens-admin requires authenticated Console access; insecure-local-mode must be false");
            }
            String path = properties.getPath();
            if (path == null || !path.startsWith("/") || "/".equals(path)
                    || path.contains("?") || path.contains("#")) {
                throw new IllegalStateException("dlz.lens.path must be an absolute path such as /lens");
            }
        };
    }

    @Bean
    WebMvcConfigurer lensAdminHomePage(LensAdminProperties properties) {
        return new WebMvcConfigurer() {
            @Override
            public void addViewControllers(ViewControllerRegistry registry) {
                registry.addRedirectViewController("/", properties.getPath().replaceAll("/+$", "") + "/");
            }
        };
    }

    private static void requireText(String value, String setting) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalStateException("dlz-lens-admin requires " + setting + " before startup");
        }
    }
}
