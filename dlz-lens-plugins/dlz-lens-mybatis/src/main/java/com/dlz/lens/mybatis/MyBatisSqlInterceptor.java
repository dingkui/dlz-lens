package com.dlz.lens.mybatis;

import com.dlz.lens.protocol.plugin.SemanticContext;
import com.dlz.lens.protocol.model.MapperLocation;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.type.TypeHandlerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.DateFormat;
import java.util.*;
import java.lang.reflect.Method;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MyBatis 拦截器
 * 作用：
 * 1. 在 JDBC 层记录 SQL 之前，将 Mapper 位置信息通过 ThreadLocal 传递
 * 2. 解析 MappedStatement 得到 Mapper 接口和 XML 位置
 * 3. 不重复记录 SQL（由 JDBC 层记录），只补充上下文信息
 */
@Intercepts({
        @Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class, org.apache.ibatis.cache.CacheKey.class, BoundSql.class}),
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class MyBatisSqlInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(MyBatisSqlInterceptor.class);
    /** Startup/lazy statement index: static definition evidence is resolved once per statement. */
    private final Map<String, MapperLocation> statementIndex = new ConcurrentHashMap<>();
    private final Runnable degraded;
    public MyBatisSqlInterceptor() { this(() -> {}); }
    public MyBatisSqlInterceptor(Runnable degraded) { this.degraded = degraded; }
    private void failure() { try { degraded.run(); } catch (Throwable ignored) { } }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        SemanticContext.Scope scope = null;
        try {
            MappedStatement ms = (MappedStatement) invocation.getArgs()[0];
            MapperLocation location = statementIndex.size() < 10000
                ? statementIndex.computeIfAbsent(ms.getId() + "|" + ms.getResource(), ignored -> resolveMapperLocation(ms))
                : resolveMapperLocation(ms);
            scope = SemanticContext.push();
            SemanticContext.setMapperLocation(location);
        } catch (Throwable captureFailure) { failure(); }
        try { return invocation.proceed(); }
        finally {
            if (scope != null) try { scope.close(); } catch (Throwable captureFailure) { failure(); }
        }
    }

    /**
     * 从 MappedStatement 解析 Mapper 位置
     */
    MapperLocation resolveMapperLocation(MappedStatement ms) {
        MapperLocation loc = new MapperLocation(ms.getId());

        try {
            // 解析 Mapper 接口：ms.getId() = "com.example.mapper.OrderMapper.selectById"
            String id = ms.getId();
            int lastDot = id.lastIndexOf('.');
            if (lastDot > 0) {
                String mapperClassName = id.substring(0, lastDot);
                String mapperMethodName = id.substring(lastDot + 1);
                loc.setMapperInterface(mapperClassName);
                loc.setMapperMethod(mapperMethodName);

                // 尝试加载 Mapper 接口获取源文件名
                try {
                    Class<?> mapperClass = Class.forName(mapperClassName, false,
                            Thread.currentThread().getContextClassLoader());
                    Class<?> sourceClass = mapperClass.getEnclosingClass() == null ? mapperClass : mapperClass.getEnclosingClass();
                    loc.setMapperFileName(sourceClass.getSimpleName() + ".java");
                    Method matched = null;
                    for (Method method : mapperClass.getDeclaredMethods()) {
                        if (method.getName().equals(mapperMethodName)) {
                            if (matched == null) matched = method;
                            else { matched = null; break; }
                        }
                    }
                    if (matched != null) loc.setMapperMethodDescriptor(jvmDescriptor(matched));
                    String sourcePath = com.dlz.lens.protocol.plugin.CaptureContexts.resolveSource(sourceClass.getName(), loc.getMapperFileName());
                    loc.setMapperLineNumber(findJavaMethodLine(sourcePath, mapperMethodName));
                } catch (ClassNotFoundException ignored) {}
            }

            // XML 资源路径
            String resource = ms.getResource();
            if (resource != null) {
                String normalized = normalizeResourceIdentity(resource);
                boolean xml = normalized.toLowerCase(Locale.ROOT).endsWith(".xml");
                if (xml) {
                    loc.setDefinitionKind("XML");
                    loc.setXmlLineNumber(findXmlStatementLine(resource, loc.getMapperMethod()));
                    loc.setXmlResource(normalized);
                } else {
                    loc.setDefinitionKind("ANNOTATION");
                }
            }
            resolveProvider(ms, loc);
        } catch (Throwable t) {
            log.debug("[dlz-lens] Resolve mapper location failed: {}", t.getMessage());
        }

        return loc;
    }

    private void resolveProvider(MappedStatement statement, MapperLocation location) {
        Object source = statement.getSqlSource();
        if (source == null || !source.getClass().getName().contains("ProviderSqlSource")) return;
        location.setDefinitionKind("PROVIDER");
        try {
            MetaObject meta = SystemMetaObject.forObject(source);
            Object providerType = meta.hasGetter("providerType") ? meta.getValue("providerType") : null;
            Object providerMethod = meta.hasGetter("providerMethod") ? meta.getValue("providerMethod") : null;
            if (providerType instanceof Class) location.setProviderClass(((Class<?>) providerType).getName());
            else if (providerType != null) location.setProviderClass(String.valueOf(providerType));
            if (providerMethod instanceof Method) location.setProviderMethod(((Method) providerMethod).getName());
            else if (providerMethod != null) location.setProviderMethod(String.valueOf(providerMethod));
        } catch (RuntimeException ignored) {
            // Provider internals vary by MyBatis version; keep the definition kind and degrade gracefully.
        }
    }

    static String jvmDescriptor(Method method) {
        StringBuilder out = new StringBuilder("(");
        for (Class<?> parameter : method.getParameterTypes()) out.append(typeDescriptor(parameter));
        return out.append(')').append(typeDescriptor(method.getReturnType())).toString();
    }

    private static String typeDescriptor(Class<?> type) {
        if (type.isArray()) return type.getName().replace('.', '/');
        if (!type.isPrimitive()) return "L" + type.getName().replace('.', '/') + ";";
        if (type == void.class) return "V";
        if (type == boolean.class) return "Z";
        if (type == byte.class) return "B";
        if (type == char.class) return "C";
        if (type == short.class) return "S";
        if (type == int.class) return "I";
        if (type == long.class) return "J";
        if (type == float.class) return "F";
        return "D";
    }

    int findJavaMethodLine(String sourcePath, String methodName) {
        if (sourcePath == null || methodName == null) return 0;
        Pattern pattern = Pattern.compile("\\b" + Pattern.quote(methodName) + "\\s*\\(");
        try {
            List<String> lines = Files.readAllLines(Paths.get(sourcePath));
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (!line.trim().startsWith("//") && pattern.matcher(line).find()) return i + 1;
            }
        } catch (IOException ignored) {}
        return 0;
    }

    int findXmlStatementLine(String resource, String statementName) {
        if (resource == null || statementName == null) return 0;
        Pattern pattern = Pattern.compile("<(?:select|insert|update|delete|sql)\\b[^>]*\\bid\\s*=\\s*['\"]"
                + Pattern.quote(statementName) + "['\"]", Pattern.CASE_INSENSITIVE);
        try (InputStream input = openResource(resource);
             BufferedReader reader = input == null ? null : new BufferedReader(new InputStreamReader(input, "UTF-8"))) {
            if (reader == null) return 0;
            String line;
            int number = 0;
            while ((line = reader.readLine()) != null) {
                number++;
                if (pattern.matcher(line).find()) return number;
            }
        } catch (IOException ignored) {}
        return 0;
    }

    private InputStream openResource(String resource) throws IOException {
        String candidate = resource.trim();
        int bracketStart = candidate.indexOf('[');
        int bracketEnd = candidate.lastIndexOf(']');
        if (bracketStart >= 0 && bracketEnd > bracketStart) candidate = candidate.substring(bracketStart + 1, bracketEnd);
        if (candidate.startsWith("file:")) {
            try { return new FileInputStream(new File(java.net.URI.create(candidate))); }
            catch (IllegalArgumentException ignored) {}
        }
        File file = new File(candidate);
        if (file.isFile()) return new FileInputStream(file);
        String classpath = candidate.replace('\\', '/');
        while (classpath.startsWith("/")) classpath = classpath.substring(1);
        return Thread.currentThread().getContextClassLoader().getResourceAsStream(classpath);
    }

    private String normalizeResourceIdentity(String resource) {
        String value = resource == null ? "" : resource.trim();
        int start = value.indexOf('[');
        int end = value.lastIndexOf(']');
        if (start >= 0 && end > start) value = value.substring(start + 1, end);
        value = value.replace('\\', '/');
        int source = value.indexOf("/src/main/resources/");
        if (source >= 0) return value.substring(source + "/src/main/resources/".length());
        int classes = value.indexOf("/target/classes/");
        if (classes >= 0) return value.substring(classes + "/target/classes/".length());
        while (value.startsWith("/")) value = value.substring(1);
        return value;
    }

    /**
     * 获取参数值字符串（用于显示）
     */
    public static String getParameterString(MappedStatement ms, BoundSql boundSql, Object parameterObject) {
        if (parameterObject == null) return null;
        try {
            List<ParameterMapping> parameterMappings = boundSql.getParameterMappings();
            if (parameterMappings == null || parameterMappings.isEmpty()) {
                return parameterObject.toString();
            }
            Configuration configuration = ms.getConfiguration();
            TypeHandlerRegistry typeHandlerRegistry = configuration.getTypeHandlerRegistry();
            if (typeHandlerRegistry.hasTypeHandler(parameterObject.getClass())) {
                return formatValue(parameterObject);
            }
            MetaObject metaObject = configuration.newMetaObject(parameterObject);
            List<String> values = new ArrayList<>();
            for (ParameterMapping pm : parameterMappings) {
                String prop = pm.getProperty();
                if (metaObject.hasGetter(prop)) {
                    Object val = metaObject.getValue(prop);
                    values.add(formatValue(val));
                } else if (boundSql.hasAdditionalParameter(prop)) {
                    Object val = boundSql.getAdditionalParameter(prop);
                    values.add(formatValue(val));
                }
            }
            return values.toString();
        } catch (Exception e) {
            return parameterObject.toString();
        }
    }

    private static String formatValue(Object val) {
        if (val == null) return "null";
        if (val instanceof String) return "'" + val + "'";
        if (val instanceof Date) {
            return "'" + DateFormat.getDateTimeInstance().format((Date) val) + "'";
        }
        return val.toString();
    }

    @Override
    public Object plugin(Object target) {
        return Plugin.wrap(target, this);
    }

    @Override
    public void setProperties(Properties properties) {}
}
