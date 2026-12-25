package com.dlz.lens.starter;

import com.dlz.lens.starter.config.LensClientAutoConfiguration;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.http.HttpAutoConfiguration;
import com.dlz.lens.starter.web.TraceTaskDecorator;
import com.dlz.lens.starter.web.TraceTaskExecutionAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.util.ClassUtils;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Starter 上下文测试：验证远程客户端无需 Console/数据库运行时即可启动、本地采集无需控制台凭据或 MyBatis、远程模式缺少端点或令牌时拒绝、以及客户端类路径边界。
 */
class DlzLensStarterContextTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    LensClientAutoConfiguration.class,
                    TraceTaskExecutionAutoConfiguration.class,
                    HttpAutoConfiguration.class,
                    TaskExecutionAutoConfiguration.class));

    @Test
    void remoteClientStartsWithoutConsoleOrDatabaseRuntime() {
        runner.withPropertyValues(
                        "dlz.lens.enabled=true",
                                                "dlz.lens.server-url=http://127.0.0.1:1",
                        "dlz.lens.token=test-token",
                        "dlz.lens.spool-enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ClientCaptureRuntime.class);
                    assertThat(context.getBean(ClientCaptureRuntime.class).getEventTransport() != null).isTrue();
                    assertThat(context).doesNotHaveBean("dlzConsoleSecurityFilter");
                    assertThat(context).doesNotHaveBean("dlzConsoleController");
                    assertThat(context).doesNotHaveBean("webSocketHandlerMapping");
                    assertThat(context).hasBean("dlzWebTraceFilter");
                    assertThat(context).hasSingleBean(TraceTaskDecorator.class);
                    assertThat(context).hasBean("dlzLensTaskExecutorCustomizer");
                    assertThat(context).hasBean("dlzRestTemplateBeanPostProcessor");
                    AsyncTaskExecutor executor = context.getBean(
                            TaskExecutionAutoConfiguration.APPLICATION_TASK_EXECUTOR_BEAN_NAME,
                            AsyncTaskExecutor.class);
                    RuntimeTraceContext.bind(new RuntimeTraceContext("starter-async"));
                    try {
                        Future<String> future = executor.submit(RuntimeTraceContext::currentTraceId);
                        assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("starter-async");
                    } finally {
                        RuntimeTraceContext.unbind();
                    }
                });
        assertClientClasspath();
    }

    @Test
    void localCollectionStartsWithoutConsoleCredentialsOrMyBatis() {
        runner.withClassLoader(new FilteredClassLoader("org.apache.ibatis", "org.mybatis"))
                .withPropertyValues("dlz.lens.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ClientCaptureRuntime.class);
                    assertThat(context).hasBean("dlzWebTraceFilter");
                    assertThat(context).doesNotHaveBean("dlzConsoleSecurityFilter");
                    assertThat(context).doesNotHaveBean("dlzConsoleController");
                    assertThat(context).doesNotHaveBean("dlzSqlWebSocketHandler");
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

    private void assertClientClasspath() {
        ClassLoader loader = getClass().getClassLoader();
        assertThat(ClassUtils.isPresent("com.dlz.lens.admin.server.DlzConsoleServerAutoConfiguration", loader)).isFalse();
        assertThat(ClassUtils.isPresent("com.dlz.lens.admin.persistence.DlzDbConsoleDatabase", loader)).isFalse();
        assertThat(ClassUtils.isPresent("org.sqlite.JDBC", loader)).isFalse();
        assertThat(loader.getResource("static/console/index.html")).isNull();
    }
}
