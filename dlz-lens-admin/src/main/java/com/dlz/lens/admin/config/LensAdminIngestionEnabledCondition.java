package com.dlz.lens.admin.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Controls the Admin ingestion endpoint. */
public class LensAdminIngestionEnabledCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String value = context.getEnvironment().getProperty("dlz.lens.ingestion-enabled", "false");
        boolean enabled = Boolean.parseBoolean(value);
        return enabled;
    }
}
