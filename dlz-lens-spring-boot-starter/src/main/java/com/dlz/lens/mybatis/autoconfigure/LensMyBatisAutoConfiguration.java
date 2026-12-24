package com.dlz.lens.mybatis.autoconfigure;

import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.mybatis.LensMyBatisSqlLogInterceptor;
import com.dlz.lens.mybatis.MyBatisSqlInterceptor;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Enables the lightweight SQL logger when this module is used without the Lens story runtime.
 * The full story collector owns MyBatis interception when it is present.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass({SqlSessionFactory.class, org.mybatis.spring.SqlSessionFactoryBean.class})
@ConditionalOnMissingBean(CaptureService.class)
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("${dlz.lens.enabled:false} && ${dlz.lens.mybatis.standalone-log-enabled:false}")
@ConditionalOnProperty(prefix = "dlz.lens.mybatis", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(LensMyBatisAutoProperties.class)
@AutoConfigureAfter(name = {
        "org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration",
        "com.dlz.lens.starter.config.LensClientAutoConfiguration"
})
public class LensMyBatisAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(LensMyBatisSqlLogInterceptor.class)
    public LensMyBatisSqlLogInterceptor lensMyBatisSqlLogInterceptor(LensMyBatisAutoProperties properties) {
        return new LensMyBatisSqlLogInterceptor(properties);
    }

    @Bean
    public SmartInitializingSingleton lensMyBatisInterceptorRegistrar(
            ObjectProvider<SqlSessionFactory> factories,
            LensMyBatisSqlLogInterceptor interceptor) {
        return () -> factories.orderedStream().forEach(factory -> registerIfNecessary(factory, interceptor));
    }

    private static void registerIfNecessary(SqlSessionFactory factory, LensMyBatisSqlLogInterceptor interceptor) {
        java.util.List<Interceptor> interceptors = factory.getConfiguration().getInterceptors();
        for (Interceptor registered : interceptors) {
            if (registered instanceof MyBatisSqlInterceptor || registered instanceof LensMyBatisSqlLogInterceptor) {
                return;
            }
        }
        factory.getConfiguration().addInterceptor(interceptor);
    }
}
