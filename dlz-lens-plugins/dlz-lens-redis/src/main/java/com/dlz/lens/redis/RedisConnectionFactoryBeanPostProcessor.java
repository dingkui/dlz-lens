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

/**
 * RedisConnectionFactory 自动包装：通过 Spring AOP 代理工厂，使每次
 * {@code getConnection()} / {@code getClusterConnection()} 返回的连接都被 {@link LensRedisConnection} 装饰。
 *
 * <p>设计思路与实现要点：</p>
 * <ul>
 *   <li>采用 {@link ProxyFactory} 而不是 JDK 动态代理，是为了在可以子类化时使用 CGLIB 代理，
 *       保持业务代码按具体实现类（如 LettuceConnectionFactory）注入的兼容性；</li>
 *   <li>当原 Bean 本身已是 JDK 动态代理或 final 类时，回退为接口代理；</li>
 *   <li>用 {@link WeakHashMap} 记录已包装的代理对象（弱引用，避免阻止垃圾回收），防止重复包装；</li>
 *   <li>只在方法真正返回 RedisConnection 时懒解析 collector 并包装；包装或解析异常直接返回原始结果；</li>
 *   <li>不接管连接的创建与关闭生命周期，只装饰返回结果。</li>
 * </ul>
 */
public final class RedisConnectionFactoryBeanPostProcessor implements BeanPostProcessor {
    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectors;
    /** 已包装过的代理集合（弱引用），用于幂等判断 */
    private final Set<Object> wrapped = Collections.newSetFromMap(new WeakHashMap<>());

    public RedisConnectionFactoryBeanPostProcessor(ObjectProvider<? extends CaptureService> collectors) { this.collectors = collectors; }

    /**
     * Bean 初始化后回调：包装 RedisConnectionFactory；不能代理或已包装时保持原 Bean。
     */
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