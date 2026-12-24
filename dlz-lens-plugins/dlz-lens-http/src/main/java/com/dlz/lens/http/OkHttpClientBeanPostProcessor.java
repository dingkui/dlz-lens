package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * OkHttpClient 自动包装：为每个 OkHttpClient Bean 注入采集拦截器
 * <p>OkHttpClient 不可变，通过 {@code newBuilder()} 重建并追加拦截器。</p>
 */
public class OkHttpClientBeanPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<? extends CaptureService> collectorProvider;

    public OkHttpClientBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof OkHttpClient) {
            OkHttpClient client = (OkHttpClient) bean;
            boolean alreadyWrapped = client.interceptors().stream()
                    .anyMatch(i -> i instanceof LensOkHttpInterceptor);
            if (!alreadyWrapped) {
                return client.newBuilder()
                        .addInterceptor(new LensOkHttpInterceptor(collectorProvider))
                        .build();
            }
        }
        return bean;
    }
}
