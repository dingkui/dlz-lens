package com.dlz.lens.starter3;

import com.dlz.lens.starter.config.LensClientAutoConfiguration;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.starter.web.TraceTaskExecutionAutoConfiguration;
import com.dlz.lens.starter.web.WebTraceFilter;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

class DlzLensBoot3ContextTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    LensClientAutoConfiguration.class,
                    TraceTaskExecutionAutoConfiguration.class));

    @Test
    void startsJakartaRemoteClientWithoutConsoleOrDatabaseRuntime() {
        runner.withPropertyValues(
                        "dlz.lens.enabled=true",
                                                "dlz.lens.server-url=http://127.0.0.1:1",
                        "dlz.lens.token=test-token",
                        "dlz.lens.spool-enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ClientCaptureRuntime.class);
                    assertThat(context.getBean(ClientCaptureRuntime.class).getEventTransport() != null).isTrue();
                    FilterRegistrationBean<?> registration = context.getBean(
                            "dlzWebTraceFilter", FilterRegistrationBean.class);
                    assertThat(registration.getFilter()).isInstanceOf(WebTraceFilter.class).isInstanceOf(Filter.class);
                    assertThat(context).doesNotHaveBean("dlzConsoleSecurityFilter");
                    assertThat(context).doesNotHaveBean("dlzConsoleController");
                    assertThat(context).doesNotHaveBean("webSocketHandlerMapping");
                });
        ClassLoader loader = getClass().getClassLoader();
        assertThat(ClassUtils.isPresent("com.dlz.lens.admin.server.DlzConsoleServerAutoConfiguration", loader)).isFalse();
        assertThat(ClassUtils.isPresent("com.dlz.lens.admin.persistence.DlzDbConsoleDatabase", loader)).isFalse();
        assertThat(ClassUtils.isPresent("org.sqlite.JDBC", loader)).isFalse();
        assertThat(loader.getResource("static/console/index.html")).isNull();
    }

    @Test
    void startsLocalCollectionWithoutConsoleCredentialsOrMyBatis() {
        runner.withClassLoader(new FilteredClassLoader("org.apache.ibatis", "org.mybatis"))
                .withPropertyValues("dlz.lens.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ClientCaptureRuntime.class);
                    assertThat(context).hasBean("dlzWebTraceFilter");
                    assertThat(context).doesNotHaveBean("dlzConsoleSecurityFilter");
                });
    }

    @Test
    void remoteModeRequiresEndpoint() {
        runner.withPropertyValues("dlz.lens.enabled=true")
                .run(context -> { assertThat(context).hasNotFailed(); assertThat(context.getBean(ClientCaptureRuntime.class).isStarted()).isFalse(); });
    }

    @Test
    void remoteModeRequiresToken() {
        runner.withPropertyValues("dlz.lens.enabled=true",
                        "dlz.lens.server-url=http://127.0.0.1:1")
                .run(context -> { assertThat(context).hasNotFailed(); assertThat(context.getBean(ClientCaptureRuntime.class).isStarted()).isFalse(); });
    }
}
