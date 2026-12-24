package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;

/**
 * RestTemplate 自动包装：为每个 RestTemplate Bean 注入采集拦截器
 * <p>拦截器内部懒解析 collector，此处不依赖 collector Bean 的创建顺序。</p>
 */
public class RestTemplateBeanPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public RestTemplateBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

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
