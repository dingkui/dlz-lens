package com.dlz.lens.mybatis.autoconfigure;

import com.dlz.lens.mybatis.LensMyBatisSqlLogProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Spring Boot configuration for standalone MyBatis SQL logging. */
@ConfigurationProperties(prefix = "dlz.lens.mybatis")
public class LensMyBatisAutoProperties extends LensMyBatisSqlLogProperties {
}
