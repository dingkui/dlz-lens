package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Lettuce 连接 Bean 自动包装：为 Spring 容器中每个 {@link StatefulRedisConnection} Bean
 * 套上 {@link LensLettuce} 代理，供直接使用 lettuce-core 的场景使用。
 *
 * <p>通过 {@link ObjectProvider} 懒解析采集服务，未启用采集时返回原 Bean。</p>
 */
public final class LettuceConnectionBeanPostProcessor implements BeanPostProcessor {
    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectors;
    public LettuceConnectionBeanPostProcessor(ObjectProvider<? extends CaptureService> collectors) { this.collectors = collectors; }
    /**
     * Bean 初始化后回调：仅处理 StatefulRedisConnection；采集服务不可用时原样返回。
     */
    @Override public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof StatefulRedisConnection)) return bean;
        CaptureService collector = collectors.getIfAvailable();
        return collector == null ? bean : LensLettuce.wrap((StatefulRedisConnection<?, ?>) bean, collector);
    }
}