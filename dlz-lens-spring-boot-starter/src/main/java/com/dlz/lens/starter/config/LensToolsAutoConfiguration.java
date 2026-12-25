package com.dlz.lens.starter.config;

import com.dlz.lens.client.api.LensTools;
import com.dlz.lens.client.capture.ClientCaptureRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.*;

/**
 * 手动埋点工具自动配置：注册 {@link LensTools} Bean（缺失时才创建），通过 ObjectProvider 懒获取采集运行时；未启用采集时工具为空操作。
 */
@Configuration(proxyBeanMethods = false)
public class LensToolsAutoConfiguration {
    @Bean @ConditionalOnMissingBean
    public LensTools lensTools(ObjectProvider<ClientCaptureRuntime> collectors) { return new LensTools(collectors::getIfAvailable); }
}
