package com.dlz.lens.starter.integration;

import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import java.util.*;

/**
 * 采集能力条件探测（SpringBootCondition）：在 Spring 检查适配器可选签名之前，仅按类名与关键方法签名判断依赖是否满足。
 *
 * <p>设计思路：</p>
 * <ul>
 * <li>PROBES 为每个适配器(jdbc/mybatis/http.*、redis.*、logback)声明必需的类与方法（支持 {@code 类#方法(参数)->返回类型} 精确探测）；</li>
 * <li>DESCRIPTORS 为各能力生成协议层 {@link com.dlz.lens.protocol.plugin.PluginDescriptor}；</li>
 * <li>{@code state} 返回 AVAILABLE / DISABLED / MISSING_DEPENDENCY / INCOMPATIBLE：总开关关闭或能力配置为 false/非法模式时禁用，类缺失为 MISSING_DEPENDENCY，方法/返回类型不符为 INCOMPATIBLE；</li>
 * <li>配置项 {@code dlz.lens.capture.<key>} 优先，其次组名 {@code dlz.lens.capture.<group>}，默认 auto。</li>
 * </ul>
 * <p>内部类 Jdbc/MyBatis/RestTemplate/OkHttp/WebClient/Feign/SpringDataRedis/Lettuce/Logback 供 @Conditional 使用。</p>
 */
public abstract class CaptureConditions extends SpringBootCondition {
    public static final Map<String, String[]> PROBES = new LinkedHashMap<>();
    static {
        PROBES.put("jdbc", new String[]{"javax.sql.DataSource#getConnection", "java.sql.Connection#prepareStatement(java.lang.String)", "java.sql.Connection#setAutoCommit(boolean)", "java.sql.Connection#commit", "java.sql.Connection#rollback"});
        PROBES.put("mybatis", new String[]{"org.apache.ibatis.session.SqlSessionFactory#getConfiguration", "org.apache.ibatis.session.Configuration#getInterceptors", "org.apache.ibatis.session.Configuration#addInterceptor(org.apache.ibatis.plugin.Interceptor)", "org.apache.ibatis.plugin.Interceptor#intercept(org.apache.ibatis.plugin.Invocation)", "org.apache.ibatis.plugin.Invocation#proceed", "org.apache.ibatis.mapping.MappedStatement#getResource", "org.apache.ibatis.mapping.MappedStatement#getSqlSource", "org.apache.ibatis.executor.Executor", "org.apache.ibatis.cache.CacheKey", "org.apache.ibatis.reflection.SystemMetaObject#forObject(java.lang.Object)"});
        PROBES.put("http.rest-template", new String[]{"org.springframework.web.client.RestTemplate#getInterceptors", "org.springframework.web.client.RestTemplate#setInterceptors(java.util.List)", "org.springframework.http.client.ClientHttpRequestExecution#execute(org.springframework.http.HttpRequest,[B)", "org.springframework.http.client.ClientHttpResponse#getRawStatusCode->int", "org.springframework.http.HttpHeaders#set(java.lang.String,java.lang.String)"});
        PROBES.put("http.okhttp", new String[]{"okhttp3.OkHttpClient#newBuilder", "okhttp3.OkHttpClient#interceptors", "okhttp3.Interceptor#intercept(okhttp3.Interceptor$Chain)"});
        PROBES.put("http.webclient", new String[]{"org.springframework.web.reactive.function.client.WebClient", "org.springframework.boot.web.reactive.function.client.WebClientCustomizer", "org.springframework.web.reactive.function.client.WebClient$Builder#filters(java.util.function.Consumer)", "org.springframework.web.reactive.function.client.ClientResponse#rawStatusCode->int", "org.springframework.web.reactive.function.client.ClientRequest#from(org.springframework.web.reactive.function.client.ClientRequest)", "org.springframework.web.reactive.function.client.ExchangeFunction#exchange(org.springframework.web.reactive.function.client.ClientRequest)", "reactor.core.publisher.Mono#doOnNext(java.util.function.Consumer)", "reactor.core.publisher.Mono#doOnError(java.util.function.Consumer)", "reactor.core.publisher.Mono#doOnCancel(java.lang.Runnable)"});
        PROBES.put("http.feign", new String[]{"feign.Client#execute(feign.Request,feign.Request$Options)", "feign.Request#headers", "feign.Request#url", "feign.Request#body", "feign.Response#status", "feign.Response#headers"});
        PROBES.put("redis.spring-data", new String[]{"org.springframework.data.redis.connection.RedisConnectionFactory#getConnection", "org.springframework.data.redis.connection.RedisConnection#close", "org.springframework.data.redis.connection.RedisConnection#isPipelined", "org.springframework.data.redis.connection.RedisConnection#isQueueing"});
        PROBES.put("redis.lettuce", new String[]{"io.lettuce.core.api.StatefulRedisConnection#sync", "io.lettuce.core.api.StatefulRedisConnection#async", "io.lettuce.core.RedisFuture", "java.util.concurrent.CompletionStage#whenComplete(java.util.function.BiConsumer)"});
        PROBES.put("logback", new String[]{"ch.qos.logback.classic.LoggerContext#getLogger(java.lang.String)", "ch.qos.logback.classic.Logger#addAppender(ch.qos.logback.core.Appender)", "ch.qos.logback.classic.Logger#detachAppender(ch.qos.logback.core.Appender)", "ch.qos.logback.core.AppenderBase#start", "ch.qos.logback.classic.spi.ILoggingEvent#getMessage", "org.slf4j.LoggerFactory#getILoggerFactory"});
    }
    public static final Map<String,com.dlz.lens.protocol.plugin.PluginDescriptor> DESCRIPTORS;
    static {
        Map<String,com.dlz.lens.protocol.plugin.PluginDescriptor> descriptors=new LinkedHashMap<>();
        for(String key:PROBES.keySet()) {
            String event=key.startsWith("http.")?"HTTP":key.startsWith("redis.")?"REDIS":key.equals("logback")?"LOG":"SQL";
            descriptors.put(key,new com.dlz.lens.protocol.plugin.PluginDescriptor(key,event));
        }
        DESCRIPTORS=Collections.unmodifiableMap(descriptors);
    }
    public static com.dlz.lens.protocol.plugin.CapabilityResult probe(Environment env,ClassLoader loader,String key) {
        String state=state(env,loader,key);
        return new com.dlz.lens.protocol.plugin.CapabilityResult(com.dlz.lens.protocol.plugin.CapabilityResult.State.valueOf(state),
            "AVAILABLE".equals(state)?"Required framework APIs found":"Prerequisite check: "+state);
    }
    private final String key;
    protected CaptureConditions(String key) { this.key = key; }
    @Override public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String state = state(context.getEnvironment(), context.getClassLoader(), key);
        return "AVAILABLE".equals(state) ? ConditionOutcome.match("Lens adapter prerequisites available") : ConditionOutcome.noMatch(state);
    }
    public static String mode(Environment env, String key) {
        String group = key.contains(".") ? key.substring(0, key.indexOf('.')) : key;
        String value = env.getProperty("dlz.lens.capture." + key);
        if (value == null) value = env.getProperty("dlz.lens.capture." + group);
        if (value == null) value = "auto";
        return value.trim().toLowerCase(Locale.ROOT);
    }
    public static String state(Environment env, ClassLoader loader, String key) {
        if (!"true".equalsIgnoreCase(env.getProperty("dlz.lens.enabled", "false"))) return "DISABLED";
        String group = key.contains(".") ? key.substring(0, key.indexOf('.')) : key;
        if ("false".equalsIgnoreCase(env.getProperty("dlz.lens.capture." + group, "auto").trim()) || "false".equals(mode(env, key))) return "DISABLED";
        if (!Arrays.asList("auto", "true").contains(mode(env, key))) return "INCOMPATIBLE";
        try {
            for (String probe : PROBES.get(key)) {
                String[] parts = probe.split("#", 2);
                Class<?> type = Class.forName(parts[0], false, loader);
                if (parts.length == 1) continue;
                String[] signature = parts[1].split("->", 2);
                String method = signature[0];
                java.lang.reflect.Method reflected;
                int begin = method.indexOf('(');
                if (begin < 0) reflected = type.getMethod(method);
                else {
                    String parameters = method.substring(begin + 1, method.length() - 1);
                    String[] names = parameters.isEmpty() ? new String[0] : parameters.split(",");
                    Class<?>[] types = new Class<?>[names.length];
                    for (int i = 0; i < names.length; i++) types[i] = "boolean".equals(names[i]) ? boolean.class : Class.forName(names[i], false, loader);
                    reflected = type.getMethod(method.substring(0, begin), types);
                }
                if (signature.length > 1 && !reflected.getReturnType().getName().equals(signature[1])) return "INCOMPATIBLE";
            }
            return "AVAILABLE";
        } catch (ClassNotFoundException absent) { return "MISSING_DEPENDENCY"; }
        catch (ReflectiveOperationException | LinkageError | RuntimeException incompatible) { return "INCOMPATIBLE"; }
    }
    public static class Jdbc extends CaptureConditions { public Jdbc() { super("jdbc"); } }
    public static class MyBatis extends CaptureConditions { public MyBatis() { super("mybatis"); } }
    public static class RestTemplate extends CaptureConditions { public RestTemplate() { super("http.rest-template"); } }
    public static class OkHttp extends CaptureConditions { public OkHttp() { super("http.okhttp"); } }
    public static class WebClient extends CaptureConditions { public WebClient() { super("http.webclient"); } }
    public static class Feign extends CaptureConditions { public Feign() { super("http.feign"); } }
    public static class SpringDataRedis extends CaptureConditions { public SpringDataRedis() { super("redis.spring-data"); } }
    public static class Lettuce extends CaptureConditions { public Lettuce() { super("redis.lettuce"); } }
    public static class Logback extends CaptureConditions { public Logback() { super("logback"); } }
}
