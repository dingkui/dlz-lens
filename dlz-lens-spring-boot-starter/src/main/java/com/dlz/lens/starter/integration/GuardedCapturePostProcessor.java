package com.dlz.lens.starter.integration;

import org.springframework.beans.factory.config.BeanPostProcessor;
import java.util.function.Supplier;

/** Only guards Lens installation; it never catches and retries a business invocation. */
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
