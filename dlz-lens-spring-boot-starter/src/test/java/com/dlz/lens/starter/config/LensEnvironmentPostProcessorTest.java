package com.dlz.lens.starter.config;

import com.dlz.lens.client.config.LensClientProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.context.properties.bind.Binder;
import static org.assertj.core.api.Assertions.*;

/**
 * 环境后处理器测试：验证通过 spring.factories 被发现、显式配置身份与自定义 Admin 路径被保留、畸形 URL 禁用采集且不回显秘密、显式禁用时不解析非法 URL。
 */
class LensEnvironmentPostProcessorTest {
    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.context.properties.EnableConfigurationProperties
    static class Application { @org.springframework.context.annotation.Bean @org.springframework.boot.context.properties.ConfigurationProperties(prefix="dlz.lens") LensClientProperties settings(){return new LensClientProperties();} }

    @Test void sqlCaptureCanBeDisabledWithEnvironmentVariables() {
        MockEnvironment env = new MockEnvironment();
        java.util.Map<String, Object> vars = new java.util.HashMap<>();
        vars.put("DLZ_LENS_CAPTURE_PARAMETERS", "false");
        vars.put("DLZ_LENS_MASK_SQL_LITERALS", "true");
        env.getPropertySources().addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(
                "systemEnvironment", vars));
        new LensEnvironmentPostProcessor().postProcessEnvironment(env, null);
        LensClientProperties config = Binder.get(env).bind("dlz.lens", LensClientProperties.class)
                .orElseGet(LensClientProperties::new);
        assertThat(config.isCaptureParameters()).isFalse();
        assertThat(config.isMaskSqlLiterals()).isTrue();
    }

    @Test void springApplicationDiscoversProcessorFromFactories() {
        org.springframework.boot.SpringApplication app = new org.springframework.boot.SpringApplication(Application.class);
        app.setWebApplicationType(org.springframework.boot.WebApplicationType.NONE);
        try (org.springframework.context.ConfigurableApplicationContext context = app.run(
                "--dlz.lens.enabled=true", "--dlz.lens.server-url=http://localhost:8090", "--dlz.lens.token=test-token",
                "--spring.application.name=orders", "--info.build.version=test-build")) {
            LensClientProperties p = context.getBean(LensClientProperties.class);
            assertThat(p.isEnabled()).isTrue();
            assertThat(p.getServerEndpoint()).isEqualTo("http://localhost:8090/lens/api/ingest/v1/events");
            assertThat(p.getToken()).isEqualTo("test-token");
            assertThat(p.getAppName()).isEqualTo("orders");
            assertThat(p.getBuildVersion()).isEqualTo("test-build");
        }
    }
    private LensClientProperties resolve(MockEnvironment env) {
        new LensEnvironmentPostProcessor().postProcessEnvironment(env, null);
        return Binder.get(env).bind("dlz.lens", LensClientProperties.class).get();
    }
    @Test void explicitIdentityAndCustomAdminPathArePreserved() {
        LensClientProperties p = resolve(new MockEnvironment().withProperty("dlz.lens.server-url", "https://host/custom/")
                .withProperty("dlz.lens.token", "secret").withProperty("dlz.lens.app-name", "explicit")
                .withProperty("spring.application.name", "fallback").withProperty("dlz.lens.build-version", "release"));
        assertThat(p.getServerEndpoint()).isEqualTo("https://host/custom/api/ingest/v1/events");
        assertThat(p.getAppName()).isEqualTo("explicit"); assertThat(p.getBuildVersion()).isEqualTo("release");
    }
    @Test void malformedUrlsDisableCaptureAndDoNotEchoSecrets() {
        for (String url : new String[]{"file:///tmp/test", "http://user:private@host/lens", "https://host/lens?token=private", "https://host/lens/api/ingest/v1/events"}) {
            assertThatThrownBy(() -> LensEnvironmentPostProcessor.endpoint(url)).isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("private");
            assertThat(resolve(new MockEnvironment().withProperty("dlz.lens.enabled", "true").withProperty("dlz.lens.server-url", url)).isEnabled()).isFalse();
        }
    }
    @Test void explicitlyDisabledDoesNotResolveInvalidUrl() {
        MockEnvironment env = new MockEnvironment().withProperty("dlz.lens.enabled", "false").withProperty("dlz.lens.server-url", "invalid");
        assertThat(resolve(env).isEnabled()).isFalse();
        assertThat(env.getPropertySources().contains("dlzLensInvalidConfiguration")).isFalse();
    }
}
