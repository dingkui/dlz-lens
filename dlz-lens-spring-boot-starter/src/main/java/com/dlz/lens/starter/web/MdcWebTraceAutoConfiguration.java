package com.dlz.lens.starter.web;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Registers traceId MDC propagation for log-only applications. */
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
