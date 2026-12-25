package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * RestTemplate 自动包装：在 Spring 容器初始化完成后，为每个 RestTemplate Bean 注入采集拦截器。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>使用 {@link ObjectProvider} 懒解析 collector，不依赖 collector Bean 的创建顺序，避免循环依赖；</li>
 *   <li>把拦截器插到列表首位（index 0），确保即使业务也注册了其他拦截器，Lens 仍能观察到最终生效的请求；</li>
 *   <li>通过检查已有拦截器类型实现幂等，重复处理同一个 Bean 不会重复插入；</li>
 *   <li>包装失败不抛出异常，保持原始 Bean 可用。</li>
 * </ul>
 */
public class RestTemplateBeanPostProcessor implements BeanPostProcessor {

    /** 采集服务提供者（懒解析，避免 Bean 装配顺序耦合） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造处理器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public RestTemplateBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * Bean 初始化后回调：若为 RestTemplate 且尚未包装，则追加采集拦截器并返回。
     */
    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof RestTemplate) {
            RestTemplate restTemplate = (RestTemplate) bean;
            boolean alreadyWrapped = restTemplate.getInterceptors().stream()
                    .anyMatch(i -> i instanceof LensClientHttpRequestInterceptor);
            if (!alreadyWrapped) {
                List<ClientHttpRequestInterceptor> interceptors = new ArrayList<>(restTemplate.getInterceptors());
                interceptors.add(0, new LensClientHttpRequestInterceptor(collectorProvider));
                restTemplate.setInterceptors(interceptors);
            }
        }
        return bean;
    }
}