package com.dlz.lens.admin.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Spring 条件注解实现：根据 {@link LensAdminProperties} 判断是否启用独立 Admin Web 端点（页面/REST/WebSocket）。
 */
public class LensAdminServerEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String value = context.getEnvironment().getProperty("dlz.lens.console-enabled", "true");
        boolean enabled = Boolean.parseBoolean(value);
        return enabled;
    }
}
