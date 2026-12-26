package com.dlz.lens.client.config;

import lombok.Getter;
import lombok.Setter;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 核心采集配置：纯 POJO，不依赖 Spring，供运行时与独立集成直接构造。
 *
 * <p>配置分组：</p>
 * <ul>
 *   <li>运行开关：enabled、captureEnabled、sampleRate、stackStrategy、captureDurationMs；</li>
 *   <li>栈与调用方：stackFilterEnabled、maxStackFrames、includePackages / excludePackages；</li>
 *   <li>数据上限：maxSqlLength、maxParameterLength、maxUrlLength、maxErrorLength；</li>
 *   <li>脱敏开关：captureParameters（默认 true）、captureBoundSql（默认 false）、maskSqlLiterals（默认 false）；</li>
 *   <li>队列与性能：queueCapacity、performanceEnabled、slowSqlThresholdMs、storyAsyncTimeoutMs；</li>
 *   <li>源码路径：sourceRoots（供 IDE 跳转源码定位）。</li>
 * </ul>
 *
 * <p>setter 中带参数校验的字段（sampleRate、stackStrategy、captureDurationMs）在非法值时会抛出
 * {@link IllegalArgumentException}；excludePackages 内置了常见框架、JDK 与代理类前缀作为默认排除列表。</p>
 */
public class CaptureConfig {

    /** 是否启用调用栈过滤压缩（保留业务与框架边界帧） */
    @Getter @Setter private boolean stackFilterEnabled = false;
    /** 是否启用性能模式（影响传输批量与 Redis 等待聚合） */
    @Getter @Setter private boolean performanceEnabled = false;
    /** 采集总开关 */
    @Getter @Setter private boolean enabled = true;
    /** 应用名称（写入事件与构建身份） */
    @Getter @Setter private String appName = "default";
    /** 构建版本（可覆盖自动探测的版本） */
    @Getter @Setter private String buildVersion;
    /** 故事等待异步分支完成的超时（毫秒） */
    @Getter @Setter private long storyAsyncTimeoutMs = 2000;
    /** 慢 SQL 阈值（毫秒） */
    @Getter @Setter private long slowSqlThresholdMs = 1000;
    /** 事件队列容量 */
    @Getter @Setter private int queueCapacity = 10000;
    /** 采集绑定参数供控制台还原 SQL。参数可能随上报和离线缓冲落盘。 */
    @Getter @Setter private boolean captureParameters = true;
    /** 默认不生成可执行 bound SQL。 */
    @Getter @Setter private boolean captureBoundSql = false;
    /** 开启后掩码 SQL 中的字符串和数字字面量。 */
    @Getter @Setter private boolean maskSqlLiterals = false;

    /** SQL 文本最大长度 */
    @Getter @Setter private int maxSqlLength = 4000;
    /** 参数值最大长度 */
    @Getter @Setter private int maxParameterLength = 256;
    /** URL 最大长度 */
    @Getter @Setter private int maxUrlLength = 2000;
    /** 错误消息最大长度 */
    @Getter @Setter private int maxErrorLength = 1000;
    /** 调用栈最大帧数 */
    @Getter @Setter private int maxStackFrames = 40;
    /** 是否启用采集（运行时策略初始值） */
    @Getter @Setter private boolean captureEnabled = true;
    /** 采样率 [0,1]，默认全采 */
    @Getter private double sampleRate = 1.0;
    /** 栈采集策略：FULL / CALLER / ERROR_SLOW / NONE */
    @Getter private String stackStrategy = "FULL";
    /** 初始临时采集窗口时长（毫秒），0 表示不设过期 */
    @Getter private long captureDurationMs = 0;
    /** 显式源码根目录集合 */
    @Getter private Set<String> sourceRoots = new HashSet<>();

    /** 业务代码包含包列表（非空时仅匹配这些包的栈帧才视为业务调用方） */
    @Getter @Setter private Set<String> includePackages = new HashSet<>();

    /** 排除包列表：框架、JDK、连接池、代理生成类等，默认覆盖常见生态 */
    @Getter @Setter private Set<String> excludePackages =
            new HashSet<>(
                    Arrays.asList(
                            "com.dlz.lens.",
                            "org.springframework.",
                            "org.apache.",
                            "org.slf4j.",
                            "ch.qos.logback.",
                            "java.",
                            "javax.",
                            "sun.",
                            "com.sun.",
                            "com.zaxxer.",
                            "org.mybatis.",
                            "org.apache.ibatis.",
                            "com.alibaba.druid.",
                            "org.apache.tomcat.",
                            "org.eclipse.jetty.",
                            "org.apache.catalina.",
                            "net.sf.cglib.",
                            "jdk.",
                            "$$Lambda",
                            "$$FastClass",
                            "$$EnhancerBy",
                            "CGLIB$$"));

    /** 设置采样率，必须在 [0,1] 范围内，否则抛 IllegalArgumentException */
    public void setSampleRate(double value) {
        if (Double.isNaN(value) || value < 0 || value > 1)
            throw new IllegalArgumentException("sampleRate must be between 0 and 1");
        this.sampleRate = value;
    }

    /** 设置栈策略（忽略大小写），只接受 FULL、CALLER、ERROR_SLOW、NONE；null 视为 FULL */
    public void setStackStrategy(String value) {
        String strategy = value == null ? "FULL" : value.toUpperCase(java.util.Locale.ROOT);
        if (!Arrays.asList("FULL", "CALLER", "ERROR_SLOW", "NONE").contains(strategy))
            throw new IllegalArgumentException(
                    "stackStrategy must be FULL, CALLER, ERROR_SLOW or NONE");
        this.stackStrategy = strategy;
    }

    /** 设置初始采集窗口时长（0~86400000 毫秒，即最多 24 小时） */
    public void setCaptureDurationMs(long value) {
        if (value < 0 || value > 86400000)
            throw new IllegalArgumentException("captureDurationMs must be between 0 and 86400000");
        this.captureDurationMs = value;
    }

    /** 设置源码根集合，null 转为空集合 */
    public void setSourceRoots(Set<String> value) {
        this.sourceRoots = value == null ? new HashSet<>() : value;
    }

}