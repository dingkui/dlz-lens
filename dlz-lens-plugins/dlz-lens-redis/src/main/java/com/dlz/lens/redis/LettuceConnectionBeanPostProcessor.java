package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import io.lettuce.core.api.StatefulRedisConnection;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

public final class LettuceConnectionBeanPostProcessor implements BeanPostProcessor {
    private final ObjectProvider<? extends CaptureService> collectors;
    public LettuceConnectionBeanPostProcessor(ObjectProvider<? extends CaptureService> collectors) { this.collectors = collectors; }
    @Override public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof StatefulRedisConnection)) return bean;
        CaptureService collector = collectors.getIfAvailable();
        return collector == null ? bean : LensLettuce.wrap((StatefulRedisConnection<?, ?>) bean, collector);
    }
}
