package com.dlz.lens.starter.web;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 轻量日志埋点自动配置（无 {@link com.dlz.lens.client.capture.ClientCaptureRuntime} Bean 时生效）：注册 {@link MdcWebTraceFilter}，为只需要 traceId 日志关联、不启用完整采集运行时的应用提供 MDC 透传。
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnMissingBean(ClientCaptureRuntime.class)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
public class MdcWebTraceAutoConfiguration {
    @Bean
    public FilterRegistrationBean<MdcWebTraceFilter> dlzMdcWebTraceFilter() {
        FilterRegistrationBean<MdcWebTraceFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new MdcWebTraceFilter());
        registration.setOrder(-100);
        return registration;
    }
}
