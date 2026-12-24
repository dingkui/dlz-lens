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
 * 为 Spring Boot 默认应用线程池安装 TraceTaskDecorator。
 * 自行创建且不经过 Boot TaskExecutorBuilder 的线程池仍需显式设置该 decorator。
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
