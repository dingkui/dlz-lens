package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import feign.Client;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * feign.Client 自动包装：为每个 feign.Client Bean 包裹 {@link LensFeignClient} 采集器。
 *
 * <p>适用于纯 Feign（feign-core）场景；Spring Cloud OpenFeign 的 Client 通常在子上下文中创建，
 * 需要在 Feign.Builder 上显式使用 {@link LensFeignClient}。</p>
 *
 * <p>实现要点：通过 {@code instanceof LensFeignClient} 判断避免重复包装，
 * 使用 {@link ObjectProvider} 懒解析采集服务，不耦合装配顺序。</p>
 */
public class FeignClientBeanPostProcessor implements BeanPostProcessor {

    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造处理器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public FeignClientBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * Bean 初始化后回调：若为 feign.Client 且尚未被 Lens 包装，则返回包装后的代理客户端。
     */
    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof Client && !(bean instanceof LensFeignClient)) {
            return new LensFeignClient((Client) bean, collectorProvider);
        }
        return bean;
    }
}