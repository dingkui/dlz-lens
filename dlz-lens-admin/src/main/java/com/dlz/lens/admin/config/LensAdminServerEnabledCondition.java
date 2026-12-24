package com.dlz.lens.admin.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Controls the independent Admin web endpoint. */
public class LensAdminServerEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String value = context.getEnvironment().getProperty("dlz.lens.console-enabled", "true");
        boolean enabled = Boolean.parseBoolean(value);
        return enabled;
    }
}
