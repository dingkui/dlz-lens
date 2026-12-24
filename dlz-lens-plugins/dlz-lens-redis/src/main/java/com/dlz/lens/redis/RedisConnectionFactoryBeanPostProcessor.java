package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureService;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.aopalliance.intercept.MethodInterceptor;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

public final class RedisConnectionFactoryBeanPostProcessor implements BeanPostProcessor {
    private final ObjectProvider<? extends CaptureService> collectors;
    private final Set<Object> wrapped = Collections.newSetFromMap(new WeakHashMap<>());

    public RedisConnectionFactoryBeanPostProcessor(ObjectProvider<? extends CaptureService> collectors) { this.collectors = collectors; }

    @Override public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof RedisConnectionFactory) || wrapped.contains(bean)) return bean;
        ProxyFactory factory = new ProxyFactory(bean);
        // Keep concrete LettuceConnectionFactory injection compatible when subclassing is possible.
        factory.setProxyTargetClass(!Proxy.isProxyClass(bean.getClass()) && !AopUtils.isJdkDynamicProxy(bean)
                && !Modifier.isFinal(bean.getClass().getModifiers()));
        factory.addAdvice((MethodInterceptor) invocation -> {
            Object result = invocation.proceed();
            if (result instanceof RedisConnection && ("getConnection".equals(invocation.getMethod().getName())
                    || "getClusterConnection".equals(invocation.getMethod().getName()))) {
                try {
                    CaptureService collector = collectors.getIfAvailable();
                    return collector == null ? result : LensRedisConnection.wrap((RedisConnection) result, collector);
                } catch (Throwable ignored) { return result; }
            }
            return result;
        });
        try {
            Object result = factory.getProxy(bean.getClass().getClassLoader());
            wrapped.add(result);
            return result;
        } catch (RuntimeException ignored) { return bean; }
    }
}
