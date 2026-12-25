package com.dlz.lens.mybatis.autoconfigure;

import com.dlz.lens.mybatis.LensMyBatisSqlLogProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Spring Boot 配置属性绑定类：把 {@code dlz.lens.mybatis.*} 前缀的配置映射到
 * {@link LensMyBatisSqlLogProperties}（enabled、showCaller、showMapper、sqlDisplayMode、loggerName）。
 *
 * <p>继承父类属性即可获得全部字段与 setter，无需重复定义。</p>
 */
@ConfigurationProperties(prefix = "dlz.lens.mybatis")
public class LensMyBatisAutoProperties extends LensMyBatisSqlLogProperties {
}