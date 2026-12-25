package com.dlz.lens.starter.integration;

import org.springframework.beans.factory.config.BeanPostProcessor;
import java.util.function.Supplier;

/**
 * 带保护的采集 BeanPostProcessor 包装器：只保护 Lens 安装过程，不捕获也不重试业务调用。
 *
 * <p>构造时创建真实后置处理器，失败则登记适配器降级；处理后若 Bean 被替换则标记已安装；对 RestTemplate 这种原地修改拦截器列表的 Bean，额外反射检查实际拦截器中是否已含 Lens 拦截器再标记 installed；任何安装异常只降级并返回原始 Bean。</p>
 */
public final class GuardedCapturePostProcessor implements BeanPostProcessor {
    private final String key;
    private final CaptureIntegrationRegistry registry;
    private BeanPostProcessor delegate;
    public GuardedCapturePostProcessor(String key, CaptureIntegrationRegistry registry, Supplier<BeanPostProcessor> factory) {
        this.key = key; this.registry = registry;
        try { delegate = factory.get(); }
        catch (RuntimeException | LinkageError failure) { registry.degraded(key); }
    }
    @Override public Object postProcessAfterInitialization(Object bean, String name) {
        if (delegate == null) return bean;
        try {
            Object result = delegate.postProcessAfterInitialization(bean, name);
            if (result != bean) registry.installed(key);
            // RestTemplate installs in-place; verify the actual interceptor rather than the BPP bean.
            if ("http.rest-template".equals(key)) {
                try {
                    Object interceptors = result.getClass().getMethod("getInterceptors").invoke(result);
                    if (interceptors instanceof Iterable) for (Object interceptor : (Iterable<?>) interceptors)
                        if (interceptor.getClass().getName().equals("com.dlz.lens.http.LensClientHttpRequestInterceptor")) registry.installed(key);
                } catch (NoSuchMethodException ignored) { /* Not a RestTemplate. */ }
                catch (ReflectiveOperationException failure) { registry.degraded(key); }
            }
            return result;
        } catch (RuntimeException | LinkageError failure) {
            registry.degraded(key);
            return bean;
        }
    }
}
