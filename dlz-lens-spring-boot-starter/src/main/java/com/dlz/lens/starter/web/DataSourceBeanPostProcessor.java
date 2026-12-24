package com.dlz.lens.starter.web;

import com.dlz.lens.client.capture.ClientCaptureRuntime;

import com.dlz.lens.jdbc.proxy.ProxyDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

import javax.sql.DataSource;

/**
 * 自动包装 Spring 容器中的所有 DataSource Bean
 * 在 Bean 初始化后用 ProxyDataSource 包装，拦截所有 JDBC 操作
 */
public class DataSourceBeanPostProcessor implements BeanPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(DataSourceBeanPostProcessor.class);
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
