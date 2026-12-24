package com.dlz.lens.client.config;

import lombok.Getter;
import lombok.Setter;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** 核心配置 - 纯 POJO，不依赖 Spring */
public class CaptureConfig {

    @Getter @Setter private boolean stackFilterEnabled = false;
    @Getter @Setter private boolean performanceEnabled = false;
    @Getter @Setter private boolean enabled = true;
    @Getter @Setter private String appName = "default";
    @Getter @Setter private String buildVersion;
    @Getter @Setter private long storyAsyncTimeoutMs = 2000;
    @Getter @Setter private long slowSqlThresholdMs = 1000;
    @Getter @Setter private int queueCapacity = 10000;
    /** 默认不采集参数值，避免密码、令牌和个人数据进入异步队列。 */
    @Getter @Setter private boolean captureParameters = false;
    /** 默认不生成可执行 bound SQL。 */
    @Getter @Setter private boolean captureBoundSql = false;
    /** 默认掩码 SQL 中的字符串和数字字面量。 */
    @Getter @Setter private boolean maskSqlLiterals = true;

    @Getter @Setter private int maxSqlLength = 4000;
    @Getter @Setter private int maxParameterLength = 256;
    @Getter @Setter private int maxUrlLength = 2000;
    @Getter @Setter private int maxErrorLength = 1000;
    @Getter @Setter private int maxStackFrames = 40;
    @Getter @Setter private boolean captureEnabled = true;
    @Getter private double sampleRate = 1.0;
    @Getter private String stackStrategy = "FULL";
    @Getter private long captureDurationMs = 0;
    @Getter private Set<String> sourceRoots = new HashSet<>();

    @Getter @Setter private Set<String> includePackages = new HashSet<>();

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

    public void setSampleRate(double value) {
        if (Double.isNaN(value) || value < 0 || value > 1)
            throw new IllegalArgumentException("sampleRate must be between 0 and 1");
        this.sampleRate = value;
    }

    public void setStackStrategy(String value) {
        String strategy = value == null ? "FULL" : value.toUpperCase(java.util.Locale.ROOT);
        if (!Arrays.asList("FULL", "CALLER", "ERROR_SLOW", "NONE").contains(strategy))
            throw new IllegalArgumentException(
                    "stackStrategy must be FULL, CALLER, ERROR_SLOW or NONE");
        this.stackStrategy = strategy;
    }

    public void setCaptureDurationMs(long value) {
        if (value < 0 || value > 86400000)
            throw new IllegalArgumentException("captureDurationMs must be between 0 and 86400000");
        this.captureDurationMs = value;
    }

    public void setSourceRoots(Set<String> value) {
        this.sourceRoots = value == null ? new HashSet<>() : value;
    }

}
