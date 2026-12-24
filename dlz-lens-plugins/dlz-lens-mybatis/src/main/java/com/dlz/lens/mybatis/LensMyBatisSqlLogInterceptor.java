package com.dlz.lens.mybatis;

import lombok.Getter;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.type.TypeHandlerRegistry;

import com.dlz.lens.protocol.plugin.CaptureContexts;

import java.sql.Statement;
import java.util.Properties;

/**
 * Optional standalone MyBatis SQL logger. It mirrors dlz-kit's logging use case and does not
 * participate in Lens story collection; use {@link MyBatisSqlInterceptor} for story mode.
 */
@Intercepts({
        @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
        @Signature(type = StatementHandler.class, method = "queryCursor", args = {Statement.class}),
        @Signature(type = StatementHandler.class, method = "update", args = {Statement.class})
})
@Getter
public class LensMyBatisSqlLogInterceptor implements Interceptor {
    private final LensMyBatisSqlLogProperties properties;

    public LensMyBatisSqlLogInterceptor() { this(new LensMyBatisSqlLogProperties()); }
    public LensMyBatisSqlLogInterceptor(LensMyBatisSqlLogProperties properties) {
        this.properties = properties == null ? new LensMyBatisSqlLogProperties() : properties;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        if (!properties.isEnabled()) return invocation.proceed();
        long start = System.currentTimeMillis();
        try {
            return invocation.proceed();
        } finally {
            org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(properties.getLoggerName());
            continueLogging(logger, invocation, start);
        }
    }

    private void continueLogging(org.slf4j.Logger logger, Invocation invocation, long start) {
        if (!logger.isDebugEnabled()) return;
        try {
            StatementHandler handler = (StatementHandler) invocation.getTarget();
            MetaObject meta = SystemMetaObject.forObject(handler);
            BoundSql boundSql = handler.getBoundSql();
            MappedStatement mappedStatement = (MappedStatement) meta.getValue("delegate.mappedStatement");
            String sql = boundSql.getSql().replaceAll("\\s+", " ").trim();
            String mapper = properties.isShowMapper() ? String.valueOf(meta.getValue("delegate.mappedStatement.id")) : "";
            String caller = properties.isShowCaller() ? resolveCaller() : "";
            String prefix = caller.isEmpty() ? "" : caller + " ";
            String mapperText = mapper.isEmpty() || "null".equals(mapper) ? "" : mapper + " ";
            logger.debug("traceId={} {}{}{}ms sql={}", CaptureContexts.currentTraceId(), prefix, mapperText,
                    System.currentTimeMillis() - start, renderSql(mappedStatement, boundSql, sql));
        } catch (Throwable ignored) {
            logger.debug("[dlz-lens] MyBatis SQL logging failed", ignored);
        }
    }

    private String renderSql(MappedStatement mappedStatement, BoundSql boundSql, String sql) {
        Object parameter = boundSql.getParameterObject();
        if ("EXECUTABLE".equalsIgnoreCase(properties.getSqlDisplayMode()) && mappedStatement != null) {
            return SqlParameterBinder.bind(sql, parameterValues(mappedStatement, boundSql));
        }
        String values = mappedStatement == null ? String.valueOf(parameter)
                : MyBatisSqlInterceptor.getParameterString(mappedStatement, boundSql, parameter);
        return values == null ? sql : sql + " params=" + values;
    }

    private java.util.List<Object> parameterValues(MappedStatement statement, BoundSql boundSql) {
        java.util.List<Object> values = new java.util.ArrayList<>();
        Object parameter = boundSql.getParameterObject();
        if (parameter == null) return values;
        Configuration configuration = statement.getConfiguration();
        TypeHandlerRegistry registry = configuration.getTypeHandlerRegistry();
        if (registry.hasTypeHandler(parameter.getClass())) { values.add(parameter); return values; }
        MetaObject meta = configuration.newMetaObject(parameter);
        for (ParameterMapping mapping : boundSql.getParameterMappings()) {
            String property = mapping.getProperty();
            if (meta.hasGetter(property)) values.add(meta.getValue(property));
            else if (boundSql.hasAdditionalParameter(property)) values.add(boundSql.getAdditionalParameter(property));
        }
        return values;
    }

    private String resolveCaller() {
        for (StackTraceElement frame : new Throwable().getStackTrace()) {
            String name = frame.getClassName();
            if (name.startsWith("org.apache.ibatis") || name.startsWith("org.mybatis")
                    || name.startsWith("org.springframework") || name.startsWith("org.apache.")
                    || name.startsWith("com.dlz.lens.mybatis") || name.startsWith("java.")
                    || name.startsWith("sun.") || name.startsWith("jdk.")
                    || name.startsWith("jakarta.") || name.startsWith("javax.")) continue;
            return "(" + frame.getFileName() + ":" + frame.getLineNumber() + ")";
        }
        return "";
    }

    @Override public Object plugin(Object target) { return Plugin.wrap(target, this); }

    @Override public void setProperties(Properties source) {
        if (source == null) return;
        if (source.getProperty("enabled") != null) properties.setEnabled(Boolean.parseBoolean(source.getProperty("enabled")));
        if (source.getProperty("showCaller") != null) properties.setShowCaller(Boolean.parseBoolean(source.getProperty("showCaller")));
        if (source.getProperty("showMapper") != null) properties.setShowMapper(Boolean.parseBoolean(source.getProperty("showMapper")));
        if (source.getProperty("sqlDisplayMode") != null) properties.setSqlDisplayMode(source.getProperty("sqlDisplayMode"));
        if (source.getProperty("loggerName") != null) properties.setLoggerName(source.getProperty("loggerName"));
    }

}
