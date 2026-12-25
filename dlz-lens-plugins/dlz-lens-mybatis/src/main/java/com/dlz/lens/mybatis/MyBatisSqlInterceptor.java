package com.dlz.lens.mybatis;

import com.dlz.lens.protocol.plugin.SemanticContext;
import com.dlz.lens.protocol.model.MapperLocation;

import lombok.extern.slf4j.Slf4j;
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

import java.text.DateFormat;
import java.util.*;
import java.lang.reflect.Method;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.regex.Pattern;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MyBatis 拦截器：只补充 Mapper 来源语义，不重复记录 SQL。
 *
 * <p>设计思路：</p>
 * <ul>
 *   <li>职责单一：SQL 事实由 JDBC 插件在真正执行时记录一次；本拦截器只在 MyBatis Executor 调用外层
 *       解析 {@link MappedStatement} 得到 {@link MapperLocation}，并通过 {@link SemanticContext} 传递给 JDBC 层，
 *       避免同一 SQL 产生重复事件；</li>
 *   <li>作用域隔离：拦截时 push 一个语义作用域，finally 中 close 恢复，保证嵌套调用与异常路径都不会污染其他 SQL；</li>
 *   <li>启动/懒加载缓存：按 {@code statementId|resource} 缓存解析结果（上限 10000 条），静态定义证据只需解析一次；</li>
 *   <li>来源解析：从 statementId 拆分 Mapper 接口与方法名，解析 JVM 方法描述符、源码文件行号（借助
 *       {@code CaptureContexts.resolveSource} 与 {@code findJavaMethodLine}）；XML 资源定位到 statement 的 id 所在行；
 *       Provider 方式通过反射读取 providerType/providerMethod；</li>
 *   <li>失败降级：解析失败或采集上下文中任何异常只用 debug 日志记录，并触发 degraded 回调，不影响业务 SQL 执行。</li>
 * </ul>
 */
@Slf4j
@Intercepts({
        @Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class, org.apache.ibatis.cache.CacheKey.class, BoundSql.class}),
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class MyBatisSqlInterceptor implements Interceptor {

    /**
     * 启动/懒加载语句索引：按 statementId + resource 缓存解析出的 Mapper 位置，
     * 静态定义证据每个语句只解析一次；ConcurrentHashMap 保证并发安全。
     */
    private final Map<String, MapperLocation> statementIndex = new ConcurrentHashMap<>();
    /** 降级回调：采集侧解析异常时通知运行时 */
    private final Runnable degraded;

    /** 默认构造器：降级回调为空操作 */
    public MyBatisSqlInterceptor() { this(() -> {}); }

    /**
     * 构造拦截器。
     *
     * @param degraded 降级回调（解析失败或采集异常时调用）
     */
    public MyBatisSqlInterceptor(Runnable degraded) { this.degraded = degraded; }

    /** 安全调用降级回调，回调本身的异常也会被吞掉 */
    private void failure() { try { degraded.run(); } catch (Throwable ignored) { } }

    /**
     * 拦截 Executor 的 query/update：解析并压入 Mapper 语义作用域，执行原始调用后恢复。
     * 采集侧任何失败都不会阻止 {@code invocation.proceed()}。
     */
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
     * 从 {@link MappedStatement} 解析 Mapper 位置：
     * <ol>
     *   <li>由 statementId（{@code namespace.method}）拆分出接口类名与方法名；</li>
     *   <li>反射加载接口类，推导源文件名、JVM 描述符，并尝试定位 Java 方法行号；</li>
     *   <li>根据 resource 后缀判断定义方式（XML / ANNOTATION），XML 时定位 statement 所在行并规范化资源路径；</li>
     *   <li>若为 Provider 方式则补充 providerClass / providerMethod。</li>
     * </ol>
     * 任何子步骤失败只降级为缺失字段，不抛出异常。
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

    /**
     * 识别 Provider 方式（{@code ProviderSqlSource}）的定义来源，通过反射读取 providerType 与 providerMethod。
     * Provider 内部字段在不同 MyBatis 版本间有差异，读取失败时保留 definitionKind=PROVIDER 并优雅降级。
     */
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

    /**
     * 生成方法的 JVM 描述符，例如 {@code (Ljava/lang/String;I)Ljava/util/List;}，
     * 作为 {@link MapperLocation#getMapperMethodDescriptor()} 的稳定标识。
     */
    static String jvmDescriptor(Method method) {
        StringBuilder out = new StringBuilder("(");
        for (Class<?> parameter : method.getParameterTypes()) out.append(typeDescriptor(parameter));
        return out.append(')').append(typeDescriptor(method.getReturnType())).toString();
    }

    /**
     * 将单个 Class 转为 JVM 类型描述符（数组用其内部名，引用类型用 L...;，基本类型用单字母）。
     */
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

    /**
     * 在源码文件中查找方法名所在行：跳过单行注释，匹配 {@code methodName(} 形式。
     *
     * @param sourcePath 源码绝对或可读路径
     * @param methodName 方法名
     * @return 行号（从 1 开始）；无法定位时返回 0
     */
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

    /**
     * 在 XML 资源中查找指定 statement id 所在行（匹配 select/insert/update/delete/sql 标签）。
     *
     * @param resource      XML 资源位置（支持 classpath、普通文件、file: 与 Spring 的 [xxx] 形式）
     * @param statementName statement 的 id
     * @return 行号（从 1 开始）；无法定位时返回 0
     */
    int findXmlStatementLine(String resource, String statementName) {
        if (resource == null || statementName == null) return 0;
        Pattern pattern = Pattern.compile("<(?:select|insert|update|delete|sql)\\b[^>]*\\bid\\s*=\\s*['\\\"]"
                + Pattern.quote(statementName) + "['\\\"]", Pattern.CASE_INSENSITIVE);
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

    /**
     * 打开 XML 资源输入流：兼容 Spring 资源描述（如 {@code file [path]}）、file: URI、文件系统路径与 classpath 资源。
     */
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

    /**
     * 规范化 XML 资源标识为 classpath 相对路径（去掉 Spring 的 [..]、/src/main/resources/、/target/classes/ 前缀，统一分隔符）。
     */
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
     * 获取参数值字符串（用于独立 SQL 日志显示）。
     *
     * <p>按 BoundSql 的 ParameterMapping 顺序从参数对象（或附加参数）中取值并格式化；
     * 参数为简单类型（无 ParameterMapping）时直接格式化；出现任何异常时回退为 {@code parameterObject.toString()}。</p>
     *
     * @param ms                MappedStatement
     * @param boundSql          BoundSql（含参数映射与附加参数）
     * @param parameterObject   参数对象（可为 null）
     * @return 格式化后的参数值字符串；参数对象为 null 时返回 null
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

    /** 格式化单个参数值：字符串与日期加单引号，null 输出 "null"，其他用 toString */
    private static String formatValue(Object val) {
        if (val == null) return "null";
        if (val instanceof String) return "'" + val + "'";
        if (val instanceof Date) {
            return "'" + DateFormat.getDateTimeInstance().format((Date) val) + "'";
        }
        return val.toString();
    }

    /** MyBatis 插件机制入口：用 {@link Plugin#wrap} 为目标对象创建代理 */
    @Override
    public Object plugin(Object target) {
        return Plugin.wrap(target, this);
    }

    /** 无额外属性需要绑定 */
    @Override
    public void setProperties(Properties properties) {}
}