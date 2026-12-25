package com.dlz.lens.starter.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.task.TaskExecutorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.task.TaskDecorator;

/**
 * 任务执行上下文传播自动配置：在 Boot 的 TaskExecutionAutoConfiguration 之前注册 {@link TraceTaskDecorator} 并通过 TaskExecutorCustomizer 安装到默认应用线程池；自定义且不经过 TaskExecutorBuilder 的线程池需显式设置 decorator。
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureBefore(name = "org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration")
@ConditionalOnClass({TaskExecutorCustomizer.class, TaskDecorator.class})
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
public class TraceTaskExecutionAutoConfiguration {

    @Bean
    public TraceTaskDecorator dlzLensTraceTaskDecorator() {
        return new TraceTaskDecorator();
    }

    @Bean
    @Order(0)
    public TaskExecutorCustomizer dlzLensTaskExecutorCustomizer(TraceTaskDecorator decorator) {
        return taskExecutor -> taskExecutor.setTaskDecorator(decorator);
    }
}
