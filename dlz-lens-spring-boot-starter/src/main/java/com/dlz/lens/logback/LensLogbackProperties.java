package com.dlz.lens.logback;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "dlz.lens.log")
@Getter
@Setter
public class LensLogbackProperties {
    private String minLevel = "WARN";

}
