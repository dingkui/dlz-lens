package com.dlz.lens.starter;

import com.dlz.lens.starter.config.*;
import com.dlz.lens.starter.integration.CaptureIntegrationRegistry;
import com.dlz.lens.client.api.LensTools;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.http.HttpAutoConfiguration;
import com.dlz.lens.redis.RedisAutoConfiguration;
import com.dlz.lens.logback.LogbackAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

/**
 * 采集隔离测试：缺失可选依赖或 Servlet 不影响非 Web 启动、总开关关闭不安装任何适配器且手动 API 为空操作、畸形端点或非法容量不导致业务上下文失败、非法属性类型只禁用采集、非法总开关跳过适配器且不阻断启动。
 */
class CaptureIsolationTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(
            LensClientAutoConfiguration.class, LensToolsAutoConfiguration.class,
            HttpAutoConfiguration.class, RedisAutoConfiguration.class, LogbackAutoConfiguration.class));
    }
    @Test void missingOptionalLibrariesAndServletDoNotPreventNonWebStartup() {
        runner().withClassLoader(new FilteredClassLoader("org.apache.ibatis", "org.mybatis",
            "org.springframework.data.redis", "io.lettuce", "okhttp3", "feign",
            "org.springframework.web", "ch.qos.logback", "javax.servlet", "jakarta.servlet"))
            .withPropertyValues("dlz.lens.enabled=true").run(c -> {
                assertThat(c).hasNotFailed().hasSingleBean(ClientCaptureRuntime.class).hasSingleBean(LensTools.class);
                assertThat(c.getBean(ClientCaptureRuntime.class).isStarted()).isFalse();
                varStates(c.getBean(CaptureIntegrationRegistry.class));
            });
    }
    private void varStates(CaptureIntegrationRegistry r) {
        for(String key:new String[]{"mybatis","redis.spring-data","redis.lettuce","http.rest-template","http.okhttp","http.webclient","http.feign","logback"})
            assertThat(r.snapshot()).containsEntry(key,"MISSING_DEPENDENCY");
    }
    @Test void masterSwitchOffInstallsNothingAndManualApiIsNoop() {
        runner().withPropertyValues("dlz.lens.enabled=false","dlz.lens.capture.jdbc=true",
            "dlz.lens.capture.http=true","dlz.lens.capture.logback=true").run(c -> {
                assertThat(c).hasNotFailed().doesNotHaveBean(ClientCaptureRuntime.class).hasSingleBean(LensTools.class);
                assertThat(c).doesNotHaveBean("dlzDataSourceBeanPostProcessor").doesNotHaveBean("dlzRestTemplateBeanPostProcessor")
                    .doesNotHaveBean("dlzWebClientCustomizer").doesNotHaveBean("dlzLensLogbackLifecycle");
                Runnable task=()->{}; assertThat(c.getBean(LensTools.class).wrap(task)).isSameAs(task);
            });
    }
    @Test void malformedEndpointOrCapacityDoesNotFailBusinessContext() {
        for (String property : new String[]{"dlz.lens.server-url=file:///invalid","dlz.lens.queue-capacity=-1"})
            runner().withPropertyValues("dlz.lens.enabled=true",property).run(c -> {
                assertThat(c).hasNotFailed().hasSingleBean(ClientCaptureRuntime.class);
                assertThat(c.getBean(ClientCaptureRuntime.class).isStarted()).isFalse();
            });
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "queue-capacity=not-a-number", "transport-request-timeout-ms=oops",
        "sample-rate=invalid", "capture-parameters=invalid", "transport-queue-capacity=2147483648"
    })
    void invalidPropertyTypesDisableCaptureAndPreserveBusiness(String property) {
        runner().withBean("business", java.util.concurrent.atomic.AtomicInteger.class,
                java.util.concurrent.atomic.AtomicInteger::new)
            .withPropertyValues("dlz.lens.enabled=true", "dlz.lens.server-url=http://127.0.0.1:1",
                "dlz.lens.token=test-token", "dlz.lens." + property).run(c -> {
                assertThat(c).hasNotFailed().hasSingleBean(ClientCaptureRuntime.class);
                assertThat(c.getBean(ClientCaptureRuntime.class).isStarted()).isFalse();
                assertThat(c.getBean(CaptureIntegrationRegistry.class).snapshot()).containsEntry("client", "DEGRADED");
                assertThat(c.getBean(java.util.concurrent.atomic.AtomicInteger.class).incrementAndGet()).isEqualTo(1);
                Runnable task = () -> {};
                assertThat(c.getBean(LensTools.class).wrap(task)).isSameAs(task);
            });
    }
    @Test void invalidMasterSwitchSkipsAdaptersWithoutFailingStartup() {
        runner().withPropertyValues("dlz.lens.enabled=invalid").run(c -> {
            assertThat(c).hasNotFailed().doesNotHaveBean(ClientCaptureRuntime.class);
            assertThat(c).doesNotHaveBean("dlzDataSourceBeanPostProcessor").doesNotHaveBean("dlzRestTemplateBeanPostProcessor");
        });
    }
}
