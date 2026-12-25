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
 * 可选的独立 MyBatis SQL 日志记录器：对标 dlz-kit 的 SQL 日志能力，不参与 Lens 故事采集。
 *
 * <p>与 {@link MyBatisSqlInterceptor} 的区别：</p>
 * <ul>
 *   <li>{@code MyBatisSqlInterceptor} 只补充 Mapper 来源语义，SQL 事实由 JDBC 插件采集；</li>
 *   <li>本拦截器面向“只想要 SQL DEBUG 日志”的独立使用场景，直接拦截 StatementHandler 的 query/queryCursor/update，
 *       在方法执行后以 DEBUG 级别输出 traceId、调用位置、Mapper、耗时与 SQL，不产生 Lens 事件；</li>
 *   <li>输出 logger 名称由配置 {@code loggerName} 决定（默认 {@code dlz-sql}），因此这里按配置动态获取 Logger，
 *       不使用 Lombok 固定类名 logger；</li>
 *   <li>所有日志逻辑异常被捕获并降级为一条 debug 日志，不影响 SQL 执行；未开启 DEBUG 时几乎零开销。</li>
 * </ul>
 */
@Intercepts({
        @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
        @Signature(type = StatementHandler.class, method = "queryCursor", args = {Statement.class}),
        @Signature(type = StatementHandler.class, method = "update", args = {Statement.class})
})
@Getter
public class LensMyBatisSqlLogInterceptor implements Interceptor {
    /** 日志配置 */
    private final LensMyBatisSqlLogProperties properties;

    /** 使用默认配置创建拦截器 */
    public LensMyBatisSqlLogInterceptor() { this(new LensMyBatisSqlLogProperties()); }

    /**
     * 使用给定配置创建拦截器。
     *
     * @param properties 配置，null 时使用默认配置
     */
    public LensMyBatisSqlLogInterceptor(LensMyBatisSqlLogProperties properties) {
        this.properties = properties == null ? new LensMyBatisSqlLogProperties() : properties;
    }

    /**
     * 拦截执行：未启用直接放行；启用时记录耗时并在 finally 中输出 SQL 日志（业务异常仍原样抛出）。
     */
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

    /**
     * 组装并输出 DEBUG 日志：traceId、可选调用位置、可选 Mapper id、耗时与 SQL。
     * 非 DEBUG 级别直接返回；任何组装失败只记录一条 debug 错误日志。
     */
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

    /**
     * 渲染 SQL 展示形式：EXECUTABLE 模式用 {@link SqlParameterBinder} 安全回填参数值；
     * 其他模式保留 ? 占位并在末尾追加 params 字符串。
     */
    private String renderSql(MappedStatement mappedStatement, BoundSql boundSql, String sql) {
        Object parameter = boundSql.getParameterObject();
        if ("EXECUTABLE".equalsIgnoreCase(properties.getSqlDisplayMode()) && mappedStatement != null) {
            return SqlParameterBinder.bind(sql, parameterValues(mappedStatement, boundSql));
        }
        String values = mappedStatement == null ? String.valueOf(parameter)
                : MyBatisSqlInterceptor.getParameterString(mappedStatement, boundSql, parameter);
        return values == null ? sql : sql + " params=" + values;
    }

    /**
     * 按 ParameterMapping 顺序提取参数值列表（用于 EXECUTABLE 模式回填）；
     * 参数为简单类型（已注册 TypeHandler）时直接作为唯一元素。
     */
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

    /**
     * 解析业务调用位置（过滤 MyBatis、Spring、JDK、Lens 自身以及 jakarta/javax 栈帧），
     * 返回形如 {@code (OrderService.java:42)} 的字符串；找不到时返回空串。
     */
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

    /** MyBatis 插件入口：使用 Plugin.wrap 编织代理 */
    @Override public Object plugin(Object target) { return Plugin.wrap(target, this); }

    /**
     * 从 MyBatis 配置属性读取同名配置项：enabled / showCaller / showMapper / sqlDisplayMode / loggerName。
     * 未提供的属性保持原值。
     */
    @Override public void setProperties(Properties source) {
        if (source == null) return;
        if (source.getProperty("enabled") != null) properties.setEnabled(Boolean.parseBoolean(source.getProperty("enabled")));
        if (source.getProperty("showCaller") != null) properties.setShowCaller(Boolean.parseBoolean(source.getProperty("showCaller")));
        if (source.getProperty("showMapper") != null) properties.setShowMapper(Boolean.parseBoolean(source.getProperty("showMapper")));
        if (source.getProperty("sqlDisplayMode") != null) properties.setSqlDisplayMode(source.getProperty("sqlDisplayMode"));
        if (source.getProperty("loggerName") != null) properties.setLoggerName(source.getProperty("loggerName"));
    }

}