package com.dlz.lens.starter.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 客户端自动配置测试：验证采集客户端无需控制台服务即可启动、远程客户端不依赖本地服务工件、配置项正确应用。
 */
class LensClientAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LensClientAutoConfiguration.class));

    @Test
    void collectionClientStartsWithoutConsoleServer() {
        runner.withPropertyValues(
                        "dlz.lens.enabled=true",
                        "dlz.lens.story-persistence-enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(com.dlz.lens.client.capture.ClientCaptureRuntime.class);
                });
    }

    @Test
    void remoteClientDoesNotRequireLocalServerArtifact() {
        runner.withPropertyValues(
                        "dlz.lens.enabled=true",
                                                "dlz.lens.server-url=http://127.0.0.1:1",
                        "dlz.lens.token=test-token",
                        "dlz.lens.spool-enabled=false")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void sqlCaptureDefaultsCanBeDisabledForAnyServer() {
        assertSqlCaptureConfiguration("http://localhost:8090");
        assertSqlCaptureConfiguration("https://lens.example.org");
    }

    private void assertSqlCaptureConfiguration(String url) {
        WebApplicationContextRunner app = runner.withPropertyValues("dlz.lens.enabled=true",
                "dlz.lens.server-url=" + url, "dlz.lens.token=test-token");
        app.run(context -> {
            com.dlz.lens.client.config.CaptureConfig config = context.getBean(com.dlz.lens.client.capture.ClientCaptureRuntime.class).getConfig();
            assertThat(config.isCaptureParameters()).isTrue();
            assertThat(config.isMaskSqlLiterals()).isFalse();
        });
        app.withPropertyValues("dlz.lens.capture-parameters=false", "dlz.lens.mask-sql-literals=true").run(context -> {
            com.dlz.lens.client.config.CaptureConfig config = context.getBean(com.dlz.lens.client.capture.ClientCaptureRuntime.class).getConfig();
            assertThat(config.isCaptureParameters()).isFalse();
            assertThat(config.isMaskSqlLiterals()).isTrue();
        });
    }

    @Test
    void clientConfigurationIsApplied() {
        runner.withPropertyValues(
                        "dlz.lens.enabled=true",
                                                "dlz.lens.server-url=http://127.0.0.1:1",
                        "dlz.lens.token=nested-token",
                        "dlz.lens.transport-batch-size=17",
                        "dlz.lens.story-persistence-enabled=false",
                        "dlz.lens.max-story-types=9",
                        "dlz.lens.capture-parameters=true",
                        "dlz.lens.sample-rate=0.25",
                        "dlz.lens.stack-strategy=CALLER",
                        "dlz.lens.capture-duration-ms=60000",
                        "dlz.lens.source-roots[0]=D:/project/src/main/java")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    com.dlz.lens.client.config.CaptureConfig core = context.getBean(com.dlz.lens.client.capture.ClientCaptureRuntime.class).getConfig();

                    assertThat(core.isCaptureParameters()).isTrue();
                    assertThat(core.getSampleRate()).isEqualTo(.25);
                    assertThat(core.getStackStrategy()).isEqualTo("CALLER");
                    assertThat(core.getCaptureDurationMs()).isEqualTo(60000);
                    assertThat(core.getSourceRoots()).contains("D:/project/src/main/java");
                });
    }
}
