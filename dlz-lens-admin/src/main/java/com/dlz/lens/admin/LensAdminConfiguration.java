package com.dlz.lens.admin;

import com.dlz.lens.admin.config.LensAdminProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import com.dlz.lens.admin.security.DefaultCredential;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LensAdminProperties.class)
public class LensAdminConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(LensAdminConfiguration.class);

    @Bean
    ApplicationListener<ApplicationReadyEvent> lensCredentialWarning(
            LensAdminProperties properties, @Value("${dlz.lens.mcp.read-token:}") String mcpToken) {
        return event -> warnOnPackagedCredentials(properties, mcpToken);
    }

    static void warnOnPackagedCredentials(LensAdminProperties properties, String mcpToken) {
        DefaultCredential.PASSWORD.warnIfDefault(LOG, properties.getPassword());
        DefaultCredential.INGESTION.warnIfDefault(LOG, properties.getIngestionToken());
        DefaultCredential.MCP_READ.warnIfDefault(LOG, mcpToken);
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
