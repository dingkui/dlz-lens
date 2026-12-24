package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import feign.Client;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * feign.Client 自动包装：为每个 feign.Client Bean 包裹 LensFeignClient 采集器
 * <p>适用于纯 Feign（feign-core）场景；Spring Cloud OpenFeign 的 Client 在子上下文中，
 * 需在 Feign.Builder 上显式使用 {@link LensFeignClient}。</p>
 */
public class FeignClientBeanPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public FeignClientBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof Client && !(bean instanceof LensFeignClient)) {
            return new LensFeignClient((Client) bean, collectorProvider);
        }
        return bean;
    }
}
