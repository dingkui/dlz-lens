package com.dlz.lens.starter.web;

import lombok.extern.slf4j.Slf4j;

import com.dlz.lens.client.capture.ClientCaptureRuntime;

import com.dlz.lens.jdbc.proxy.ProxyDataSource;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

import javax.sql.DataSource;

/**
 * DataSource 自动包装后置处理器：在 Bean 初始化后，若存在已启动的采集运行时且尚未包装，则返回 {@link ProxyDataSource} 代理以拦截所有 JDBC 操作；重复包装与未启动时原样返回。
 */
@Slf4j
public class DataSourceBeanPostProcessor implements BeanPostProcessor {

    private final ObjectProvider<ClientCaptureRuntime> collectorProvider;

    public DataSourceBeanPostProcessor(ObjectProvider<ClientCaptureRuntime> collectorProvider) {
        this.collectorProvider = collectorProvider;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DataSource) {
            DataSource ds = (DataSource) bean;
            // 避免重复包装
            if (ProxyDataSource.isWrapped(ds)) {
                return bean;
            }
            ClientCaptureRuntime collector = collectorProvider.getIfAvailable();
            if (collector == null || !collector.isStarted()) {
                return bean;
            }
            log.debug("[dlz-lens] Wrapping DataSource bean: {}", beanName);
            return ProxyDataSource.wrap(ds, collector);
        }
        return bean;
    }
}
