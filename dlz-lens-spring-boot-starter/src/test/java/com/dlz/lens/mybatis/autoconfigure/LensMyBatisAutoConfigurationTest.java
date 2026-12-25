package com.dlz.lens.mybatis.autoconfigure;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.mybatis.LensMyBatisSqlLogInterceptor;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.defaults.DefaultSqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 独立 MyBatis 日志自动配置测试：验证仅在显式开启时注册、可通过属性关闭、存在故事采集器时自动退让。
 */
class LensMyBatisAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(LensMyBatisAutoConfiguration.class))
            .withUserConfiguration(MyBatisConfiguration.class);

    @Test
    void registersStandaloneInterceptorOnlyWhenExplicit() {
        runner.withPropertyValues("dlz.lens.enabled=true", "dlz.lens.mybatis.standalone-log-enabled=true").run(context -> {
            assertThat(context).hasSingleBean(LensMyBatisSqlLogInterceptor.class);
            SqlSessionFactory factory = context.getBean(SqlSessionFactory.class);
            assertThat(factory.getConfiguration().getInterceptors())
                    .filteredOn(LensMyBatisSqlLogInterceptor.class::isInstance)
                    .hasSize(1);
        });
    }

    @Test
    void canBeDisabledByProperty() {
        runner.withPropertyValues("dlz.lens.mybatis.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(LensMyBatisSqlLogInterceptor.class));
    }

    @Test
    void backsOffWhenStoryCollectorExists() {
        runner.withUserConfiguration(StoryConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean(LensMyBatisSqlLogInterceptor.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class MyBatisConfiguration {
        @Bean
        SqlSessionFactory sqlSessionFactory() {
            return new DefaultSqlSessionFactory(new org.apache.ibatis.session.Configuration());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class StoryConfiguration {
        @Bean
        RecordingRuntime sqlCollector() {
            return new RecordingRuntime(new CaptureConfig());
        }
    }
}
