package com.dlz.lens.logback;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import com.dlz.lens.protocol.plugin.CaptureService;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

/**
 * Logback 采集生命周期：容器初始化时把 {@link LensLogbackAppender} 挂到 ROOT logger 并启动，向集成注册表上报 installed/degraded；销毁时从 ROOT logger 摘除并停止 appender。
 *
 * <p>注意：LoggerFactory 仅用于获取 LoggerContext，不自行声明日志记录器。采集未启动或 Logger 实现非 Logback 时直接跳过。</p>
 */
public class LensLogbackLifecycle implements InitializingBean, DisposableBean {
    private final CaptureService collector;
    private final LensLogbackProperties properties;
    private LensLogbackAppender appender;
    private com.dlz.lens.starter.integration.CaptureIntegrationRegistry integrations;

    public LensLogbackLifecycle(CaptureService collector, LensLogbackProperties properties) {
        this.collector = collector;
        this.properties = properties;
    }

    public LensLogbackLifecycle(CaptureService collector, LensLogbackProperties properties,
            com.dlz.lens.starter.integration.CaptureIntegrationRegistry integrations) {
        this(collector, properties); this.integrations = integrations;
    }

    @Override
    public void afterPropertiesSet() {
        if (!collector.isStarted()) return;
        try {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext)) {
            if (integrations != null) integrations.degraded("logback"); return;
        }
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        appender = new LensLogbackAppender(collector, Level.toLevel(properties.getMinLevel(), Level.WARN));
        appender.setContext(context);
        appender.start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
        if (integrations != null) integrations.installed("logback");
        } catch (RuntimeException | LinkageError failure) { if (integrations != null) integrations.degraded("logback"); }
    }

    @Override
    public void destroy() {
        if (appender == null) return;
        if (appender.getContext() instanceof LoggerContext) {
            ((LoggerContext) appender.getContext()).getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(appender);
        }
        appender.stop();
    }
}
