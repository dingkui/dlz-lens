package com.dlz.lens.logback;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Logback 故事日志配置属性（前缀 {@code dlz.lens.log}）：{@code min-level} 最低采集级别，默认 WARN。
 */
@ConfigurationProperties(prefix = "dlz.lens.log")
@Getter
@Setter
public class LensLogbackProperties {
    private String minLevel = "WARN";

}
