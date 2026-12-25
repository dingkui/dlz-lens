package com.dlz.lens.starter.web;

import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.SimpleAsyncTaskExecutorCustomizer;
import org.springframework.boot.task.ThreadPoolTaskExecutorCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.task.TaskDecorator;

/**
 * Boot 4 任务执行上下文传播自动配置：为 Spring Boot 4 默认应用线程池安装 {@link TraceTaskDecorator}。
 *
 * <p>实现差异：Boot 4 把 Boot 2/3 的统一 {@code TaskExecutorCustomizer} 拆分为面向具体执行器的
 * {@link ThreadPoolTaskExecutorCustomizer} 与 {@link SimpleAsyncTaskExecutorCustomizer}；本类同时注册两者，
 * 覆盖 {@code spring.task.execution.mode=auto/thread-pool/simple} 三种模式，并沿用共享的
 * {@link TraceTaskDecorator} 完成异步上下文传播与分支计数释放。</p>
 *
 * <p>仍在 Boot 的 {@code TaskExecutionAutoConfiguration} 之前生效；自行创建且不经过 Boot 构建器的线程池
 * 需要显式设置 {@link TraceTaskDecorator}。</p>
 */
@Configuration(proxyBeanMethods = false)
@AutoConfigureBefore(name = "org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration")
@ConditionalOnClass({ThreadPoolTaskExecutorCustomizer.class, TaskDecorator.class})
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
public class TraceTaskExecutionAutoConfiguration {

    /** 注册可复用的跟踪任务装饰器 */
    @Bean
    public TraceTaskDecorator dlzLensTraceTaskDecorator() {
        return new TraceTaskDecorator();
    }

    /** 为 Boot 4 线程池模式的任务执行器安装装饰器 */
    @Bean
    @Order(0)
    public ThreadPoolTaskExecutorCustomizer dlzLensTaskExecutorCustomizer(TraceTaskDecorator decorator) {
        return taskExecutor -> taskExecutor.setTaskDecorator(decorator);
    }

    /** 为 Boot 4 简单异步执行器模式（如虚拟线程模式）安装装饰器 */
    @Bean
    @Order(0)
    public SimpleAsyncTaskExecutorCustomizer dlzLensSimpleAsyncTaskExecutorCustomizer(TraceTaskDecorator decorator) {
        return taskExecutor -> taskExecutor.setTaskDecorator(decorator);
    }
}
