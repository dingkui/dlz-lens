package com.dlz.lens.starter.config;

import lombok.extern.slf4j.Slf4j;
import com.dlz.lens.client.config.LensClientProperties;

import com.dlz.lens.client.capture.ClientCaptureRuntime;
import com.dlz.lens.client.capture.LensTasks;
import com.dlz.lens.starter.task.BackgroundTaskAdvisor;
import com.dlz.lens.starter.task.BusinessMethodAdvisor;
import com.dlz.lens.starter.web.BusinessResultAdvice;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Role;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.mybatis.MyBatisSqlInterceptor;
import com.dlz.lens.starter.web.DataSourceBeanPostProcessor;
import com.dlz.lens.starter.web.WebTraceFilter;
import com.dlz.lens.starter.web.StoryEntryInterceptor;
import com.dlz.lens.client.transport.RemoteHttpEventTransport;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.AutoConfigurationPackages;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.dlz.lens.starter.integration.*;
import org.springframework.core.env.Environment;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.HashSet;

/**
 * DLZ Lens 业务侧采集客户端自动配置（Boot 2 / javax）：把采集模块组装进业务应用。
 *
 * <p>启动流程：绑定 {@code dlz.lens.*} 配置 → 构建 {@link CaptureConfig}（含数据策略、业务包含包默认取自动配置包、追加排除包）→ 创建 {@link ClientCaptureRuntime} → 校验 server-url 与 token → 创建 {@link RemoteHttpEventTransport} 并启动。采集初始化失败或配置非法时只标记 client 降级并记录不含敏感值的告警，业务启动继续。</p>
 *
 * <p>同时注册：JDBC DataSource 后置处理器、Servlet 的 WebTraceFilter 与 StoryEntryInterceptor、MyBatis 拦截器（若存在）、可选 BusinessMethodAdvisor/BackgroundTaskAdvisor、LensTools，以及 ApplicationReadyEvent 时的路由登记。</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "dlz.lens.enabled", havingValue = "true")
@org.springframework.context.annotation.Import(CaptureRegistryAutoConfiguration.class)
public class LensClientAutoConfiguration {


    // Bind inside the guarded lifecycle, not Spring's fatal configuration-properties bean creation.
    private LensClientProperties properties = new LensClientProperties();
    private final Environment environment;
    private final BeanFactory beanFactory;
    private ClientCaptureRuntime collector;
    private final CaptureIntegrationRegistry integrations;

    public LensClientAutoConfiguration(Environment environment, BeanFactory beanFactory, CaptureIntegrationRegistry integrations) {
        this.environment = environment;
        this.beanFactory = beanFactory;
        this.integrations = integrations;
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void registerCatalogMappings() {
        if (collector == null || !"true".equalsIgnoreCase(environment.getProperty("dlz.lens.catalog.register"))) return;
        try {
            MappingRegistration.start(beanFactory, properties, collector.getBuildIdentity());
        } catch (RuntimeException | LinkageError ignored) {
            log.warn("[dlz-lens] mapping registration unavailable");
        }
    }

    @PostConstruct
    public void init() {
        try {
        properties = Binder.get(environment).bind("dlz.lens", LensClientProperties.class)
                .orElseGet(LensClientProperties::new);
        // 构建核心配置
        CaptureConfig config = new CaptureConfig();
        config.setEnabled(true);
        config.setAppName(properties.getAppName());
        config.setBuildVersion(properties.getBuildVersion());


        config.setStoryAsyncTimeoutMs(properties.getStoryAsyncTimeoutMs());


        config.setSlowSqlThresholdMs(properties.getSlowSqlThresholdMs());
        config.setQueueCapacity(properties.getQueueCapacity());



        applyDataPolicy(config);
        if (properties.getIncludePackages() != null) {
            config.setIncludePackages(new HashSet<>(java.util.Arrays.asList(properties.getIncludePackages())));
        } else if (AutoConfigurationPackages.has(beanFactory)) {
            config.setIncludePackages(new HashSet<>(AutoConfigurationPackages.get(beanFactory)));
        }
        if (properties.getExcludePackages() != null) {
            HashSet<String> excl = new HashSet<>(config.getExcludePackages());
            excl.addAll(java.util.Arrays.asList(properties.getExcludePackages()));
            config.setExcludePackages(excl);
        }

        // 创建 collector
        this.collector = new ClientCaptureRuntime(config);
        collector.setCaptureFailureListener(integrations::degraded);
        boolean validRemote = properties.getServerEndpoint() != null
                && properties.getToken() != null && !properties.getToken().trim().isEmpty();
        if (!validRemote) {
            integrations.degraded("client");
            log.warn("[dlz-lens] capture disabled: configure Admin server-url and token; business startup continues");
            return;
        }
        collector.setRemoteEventTransport(new RemoteHttpEventTransport(properties,
                collector.getBuildIdentity(), integrations::snapshot));
        collector.start();
        log.info("[dlz-lens] collection client started: app={}, build={}",
                properties.getAppName(),
                collector.getBuildIdentity().getBuildId());
        } catch (RuntimeException | LinkageError failure) {
            integrations.degraded("client");
            if (collector != null) try { collector.stop(); } catch (Throwable ignored) { }
            else collector = new ClientCaptureRuntime(new CaptureConfig());
            if (failure instanceof BindException) {
                // Never log the exception/value: configuration may contain credentials.
                log.warn("[dlz-lens] invalid configuration property {}; collection unavailable, business startup continues",
                        ((BindException) failure).getName());
            } else {
                log.warn("[dlz-lens] initialization failed; collection unavailable, business startup continues");
            }
        }
    }

    @PreDestroy
    public void destroy() {
        if (collector != null) {
            collector.stop();
        }
    }

    // ========== ClientCaptureRuntime Bean ==========
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnProperty(name = "dlz.lens.method.enabled", havingValue = "true")
    public static BusinessMethodAdvisor lensBusinessMethodAdvisor(Environment env, ObjectProvider<ClientCaptureRuntime> runtime) {
        String[] includes;
        try {
            includes = Binder.get(env).bind("dlz.lens.method.includes", String[].class).orElse(new String[0]);
        } catch (RuntimeException invalid) {
            includes = new String[0];
        }
        return new BusinessMethodAdvisor(runtime, includes);
    }

    @Bean
    public LensTasks lensTasks(ClientCaptureRuntime runtime) {
        return new LensTasks(runtime);
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnProperty(name = "dlz.lens.tasks.enabled", havingValue = "true")
    public static BackgroundTaskAdvisor lensBackgroundTaskAdvisor(ObjectProvider<LensTasks> provider) {
        return new BackgroundTaskAdvisor(provider);
    }

    @Bean
    public ClientCaptureRuntime lensClientCaptureRuntime() {
        return collector;
    }

    @Configuration(proxyBeanMethods = false)
    @org.springframework.context.annotation.Conditional(CaptureConditions.Jdbc.class)
    public static class JdbcConfiguration {
        @Bean
        public static org.springframework.beans.factory.config.BeanPostProcessor dlzDataSourceBeanPostProcessor(
                ObjectProvider<ClientCaptureRuntime> collectors, CaptureIntegrationRegistry integrations) {
            return new GuardedCapturePostProcessor("jdbc", integrations, () -> new DataSourceBeanPostProcessor(collectors));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    public static class WebConfiguration implements WebMvcConfigurer {
        @Bean
        @ConditionalOnProperty(name = "dlz.lens.business-success-code")
        public BusinessResultAdvice dlzBusinessResultAdvice(
                @Value("${dlz.lens.business-success-code}") String successCode) {
            return new BusinessResultAdvice(successCode);
        }

        @Bean
        public FilterRegistrationBean<WebTraceFilter> dlzWebTraceFilter(LensClientAutoConfiguration client, ClientCaptureRuntime collector) {
            FilterRegistrationBean<WebTraceFilter> reg = new FilterRegistrationBean<>();
            reg.setFilter(new WebTraceFilter("/lens", collector));
            reg.addUrlPatterns("/*"); reg.setOrder(Integer.MIN_VALUE + 100); reg.setName("dlzWebTraceFilter");
            return reg;
        }
        @Override public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new StoryEntryInterceptor()).addPathPatterns("/**");
        }
    }

    // ========== MyBatis 拦截器自动注册（如果有 mybatis-spring） ==========
    @Configuration
    @org.springframework.context.annotation.Conditional(CaptureConditions.MyBatis.class)
    public static class MyBatisConfiguration {
        @Autowired
        public void configureMyBatis(ObjectProvider<SqlSessionFactory> sqlSessionFactories, CaptureIntegrationRegistry integrations) {
            MyBatisSqlInterceptor interceptor = new MyBatisSqlInterceptor(() -> integrations.degraded("mybatis"));
            sqlSessionFactories.orderedStream().forEach(factory -> {
                try {
                org.apache.ibatis.session.Configuration config = factory.getConfiguration();
                boolean registered = config.getInterceptors().stream()
                        .anyMatch(existing -> existing instanceof MyBatisSqlInterceptor);
                if (!registered) {
                    config.addInterceptor(interceptor);
                    log.info("[dlz-lens] MyBatis interceptor registered");
                }
                integrations.installed("mybatis");
                } catch (RuntimeException | LinkageError failure) { integrations.degraded("mybatis"); }
            });
        }
    }

    private void applyDataPolicy(CaptureConfig config) {
        config.setCaptureEnabled(properties.isCaptureEnabled());
        config.setSampleRate(properties.getSampleRate());
        config.setStackStrategy(properties.getStackStrategy());
        config.setCaptureDurationMs(properties.getCaptureDurationMs());
        if (properties.getSourceRoots() != null)
            config.setSourceRoots(new HashSet<>(java.util.Arrays.asList(properties.getSourceRoots())));
        config.setCaptureParameters(properties.isCaptureParameters());
        config.setCaptureBoundSql(properties.isCaptureBoundSql());
        config.setMaskSqlLiterals(properties.isMaskSqlLiterals());
        config.setMaxSqlLength(properties.getMaxSqlLength());
        config.setMaxParameterLength(properties.getMaxParameterLength());
        config.setMaxUrlLength(properties.getMaxUrlLength());
        config.setMaxErrorLength(properties.getMaxErrorLength());
        config.setStackFilterEnabled(properties.isStackFilterEnabled());
        config.setPerformanceEnabled(properties.isPerformanceEnabled());
        config.setMaxStackFrames(properties.getMaxStackFrames());
    }

}
