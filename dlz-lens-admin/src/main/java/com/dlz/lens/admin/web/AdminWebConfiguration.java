package com.dlz.lens.admin.web;
import com.dlz.lens.admin.persistence.AdminPersistenceConfiguration;
import com.dlz.lens.admin.persistence.EvidencePersistence;
import com.dlz.lens.admin.ingestion.EventIngestionService;
import com.dlz.lens.admin.ingestion.EventIngestionController;


import com.dlz.lens.admin.api.ConsoleController;
import com.dlz.lens.admin.api.StoryWorkspaceController;
import com.dlz.lens.admin.api.InvestigationController;
import com.dlz.lens.admin.workspace.SavedStoryStore;
import com.dlz.lens.admin.config.LensAdminIngestionEnabledCondition;
import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.config.LensAdminServerEnabledCondition;
import com.dlz.lens.admin.security.ConsoleAccessControl;
import com.dlz.lens.admin.security.DefaultCredential;
import com.dlz.lens.admin.security.ConsoleSecurityFilter;
import com.dlz.lens.admin.security.ConsoleWebSocketHandshakeInterceptor;
import com.dlz.lens.admin.ws.SqlWebSocketHandler;
import com.dlz.lens.admin.ws.WsSqlEventListener;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import jakarta.annotation.PostConstruct;

/**
 * Lens Console 服务端自动配置。
 * 只负责浏览器访问面：认证、REST API、WebSocket 与静态页面。
 */
@Configuration
@AutoConfigureAfter(AdminPersistenceConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBean(AdminEventProcessor.class)
@org.springframework.context.annotation.Conditional(LensAdminServerEnabledCondition.class)
@EnableConfigurationProperties(LensAdminProperties.class)
public class AdminWebConfiguration implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(AdminWebConfiguration.class);

    private final LensAdminProperties properties;

    public AdminWebConfiguration(LensAdminProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void validateAccessPolicy() {
        new ConsoleAccessControl(properties).validateConfiguration();
        log.info("[dlz-lens] console server started: path={}", normalizedPath());
    }

    @Bean
    public FilterRegistrationBean<ConsoleSecurityFilter> dlzConsoleSecurityFilter(
            @org.springframework.beans.factory.annotation.Value("${dlz.lens.mcp.read-token:}") String mcpToken,
            @org.springframework.beans.factory.annotation.Value("${dlz.lens.mcp.write-token:}") String writer) {
        FilterRegistrationBean<ConsoleSecurityFilter> registration = new FilterRegistrationBean<>();
        DefaultCredential.validateTokens(properties.getIngestionToken(), mcpToken);
        if (!writer.isBlank() && (writer.equals(mcpToken) || writer.equals(properties.getIngestionToken())))
            throw new IllegalArgumentException("Knowledge writer requires a separate token");
        registration.setFilter(new ConsoleSecurityFilter(properties, mcpToken, writer));
        registration.addUrlPatterns(normalizedPath() + "/*");
        registration.setOrder(Integer.MIN_VALUE + 50);
        registration.setName("dlzConsoleSecurityFilter");
        return registration;
    }

    @Bean
    public ConsoleController dlzConsoleController(AdminEventProcessor collector,
                                                   ObjectProvider<SqlWebSocketHandler> wsHandlerProvider) {
        return new ConsoleController(collector.getStorage(), properties, wsHandlerProvider, collector);
    }

    @Bean
    @ConditionalOnMissingBean(SavedStoryStore.class)
    public SavedStoryStore dlzSavedStoryStore(
            ObjectProvider<EvidencePersistence> persistenceProvider) {
        EvidencePersistence persistence = persistenceProvider.getIfAvailable();
        return persistence == null ? new SavedStoryStore() : persistence.getSavedStories();
    }

    @Bean
    public StoryWorkspaceController dlzStoryWorkspaceController(AdminEventProcessor collector, SavedStoryStore savedStories) {
        return new StoryWorkspaceController(collector, properties, savedStories);
    }

    @Bean
    public InvestigationController dlzInvestigationController(AdminEventProcessor collector, SavedStoryStore savedStories,
                                                             ListableBeanFactory beans) {
        return new InvestigationController(collector, properties, savedStories, beans);
    }

    @Bean
    @org.springframework.context.annotation.Conditional(LensAdminIngestionEnabledCondition.class)
    public EventIngestionService dlzRemoteEventIngestionService(
            AdminEventProcessor collector, EvidencePersistence persistence,
            AdminPersistenceConfiguration.StoryStoreAttachment storyStore) {
        return new EventIngestionService(collector,persistence.getDatabase(),10000,properties.getStorage().getRetentionDays(),properties.isPerformanceEnabled());
    }

    @Bean
    @org.springframework.context.annotation.Conditional(LensAdminIngestionEnabledCondition.class)
    public EventIngestionController dlzRemoteIngestionController(EventIngestionService ingestion,
            @org.springframework.beans.factory.annotation.Value("${dlz.lens.file-queue-path:data/lens-inbox}") String path)
            throws java.io.IOException {
        return new EventIngestionController(ingestion,properties,path);
    }

    @Configuration
    @ConditionalOnClass(name = "org.springframework.web.socket.config.annotation.WebSocketConfigurer")
    @EnableWebSocket
    public static class WebSocketConfiguration implements WebSocketConfigurer {

        private final LensAdminProperties properties;
        private final AdminEventProcessor collector;

        public WebSocketConfiguration(LensAdminProperties properties, AdminEventProcessor collector) {
            this.properties = properties;
            this.collector = collector;
        }

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            if (!properties.isWebsocketEnabled()) return;
            org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration registration =
                    registry.addHandler(dlzSqlWebSocketHandler(), normalizedPath(properties) + "/ws")
                            .addInterceptors(new ConsoleWebSocketHandshakeInterceptor(properties));
            if (properties.getAllowedOrigins().length > 0) {
                registration.setAllowedOrigins(properties.getAllowedOrigins());
            }
        }

        @Bean
        public SqlWebSocketHandler dlzSqlWebSocketHandler() {
            return new SqlWebSocketHandler();
        }

        @Bean
        public WsSqlEventListener dlzWsSqlEventListener(SqlWebSocketHandler handler) {
            WsSqlEventListener listener = new WsSqlEventListener(handler);
            collector.addListener(listener);
            return listener;
        }
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(normalizedPath() + "/**")
                .addResourceLocations("classpath:/static/console/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        String path = normalizedPath();
        registry.addViewController(path).setViewName("redirect:" + path + "/");
        registry.addViewController(path + "/").setViewName("forward:" + path + "/index.html");
    }

    private String normalizedPath() {
        return normalizedPath(properties);
    }

    private static String normalizedPath(LensAdminProperties properties) {
        return properties.getPath().replaceAll("/+$", "");
    }
}
