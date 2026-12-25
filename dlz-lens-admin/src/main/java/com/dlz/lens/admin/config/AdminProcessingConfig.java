package com.dlz.lens.admin.config;

import lombok.Getter;
import lombok.Setter;

/**
 * Admin 处理层核心配置 POJO：定义队列容量、故事/索引/清理等处理与保留参数，不依赖 Spring。
 */
@Getter
@Setter
public class AdminProcessingConfig {

    private boolean enabled = true;
    private String appName = "default";
    private String buildVersion;
    private boolean storyEnabled = true;
    private int maxStoryTypes = 5000;
    private int maxRecords = 1000;
    private int maxTraces = 500;
    private long slowSqlThresholdMs = 1000;
    private int nPlusOneThreshold = 4;
    private long largeTxDurationMs = 2000;
    private int largeTxStatementCount = 20;
    /** 默认不采集参数值，避免密码、令牌和个人数据进入异步队列。 */
    private boolean captureParameters = false;
    /** 默认不生成可执行 bound SQL。 */
    private boolean captureBoundSql = false;
    /** 默认掩码 SQL 中的字符串和数字字面量。 */
    private boolean maskSqlLiterals = true;

    private int maxSqlLength = 4000;
    private int maxParameterLength = 256;
    private int maxUrlLength = 2000;
    private int maxErrorLength = 1000;
    private int maxStackFrames = 40;

}
