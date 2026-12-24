package com.dlz.lens.starter.config;

import com.dlz.lens.client.api.LensTools;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
public class LensToolsAutoConfiguration {
    @Bean @ConditionalOnMissingBean
    public LensTools lensTools(ObjectProvider<ClientCaptureRuntime> collectors) { return new LensTools(collectors::getIfAvailable); }
}
