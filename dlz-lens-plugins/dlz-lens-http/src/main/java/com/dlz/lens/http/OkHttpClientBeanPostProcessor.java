package com.dlz.lens.http;

import com.dlz.lens.protocol.plugin.CaptureService;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * OkHttpClient 自动包装：为每个 OkHttpClient Bean 注入采集拦截器。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>OkHttpClient 自身不可变，因此通过 {@code newBuilder()} 重建一个新实例，再追加拦截器；</li>
 *   <li>通过 {@code interceptors()} 检查是否已包含 {@link LensOkHttpInterceptor}，保证幂等；</li>
 *   <li>使用 ObjectProvider 懒解析 collector，不依赖 Bean 创建顺序。</li>
 * </ul>
 */
public class OkHttpClientBeanPostProcessor implements BeanPostProcessor {

    /** 采集服务提供者（懒解析） */
    private final ObjectProvider<? extends CaptureService> collectorProvider;

    /**
     * 构造处理器。
     *
     * @param collectorProvider 采集服务提供者
     */
    public OkHttpClientBeanPostProcessor(ObjectProvider<? extends CaptureService> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    /**
     * Bean 初始化后回调：若为 OkHttpClient 且尚未包装，则返回追加了采集拦截器的新客户端。
     */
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