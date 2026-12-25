package com.dlz.lens.admin.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Spring 条件注解实现：根据 {@link LensAdminProperties} 判断是否启用 Admin 数据接收（ingestion）入口。
 */
public class LensAdminIngestionEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String value = context.getEnvironment().getProperty("dlz.lens.ingestion-enabled", "false");
        boolean enabled = Boolean.parseBoolean(value);
        return enabled;
    }
}
