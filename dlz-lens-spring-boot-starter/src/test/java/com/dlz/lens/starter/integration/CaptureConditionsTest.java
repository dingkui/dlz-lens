package com.dlz.lens.starter.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

/**
 * 能力条件与状态注册测试：验证组级 false 覆盖显式子项且旧开关无效、缺失依赖与不兼容方法返回不同状态、状态反映安装与运行时失败。
 */
class CaptureConditionsTest {
    private final ClassLoader loader = getClass().getClassLoader();
    private MockEnvironment enabled() { return new MockEnvironment().withProperty("dlz.lens.enabled", "true"); }
    @Test void groupFalseWinsOverExplicitChildAndOldSwitchHasNoEffect() {
        MockEnvironment env = enabled().withProperty("dlz.lens.capture.http", "false")
                .withProperty("dlz.lens.capture.http.rest-template", "true");
        assertThat(CaptureConditions.state(env, loader, "http.rest-template")).isEqualTo("DISABLED");
        assertThat(CaptureConditions.mode(enabled().withProperty("dlz.lens.log.enabled", "false"), "logback")).isEqualTo("auto");
    }
    @Test void missingDependencyAndIncompatibleMethodAreDistinct() {
        assertThat(CaptureConditions.state(enabled(), new FilteredClassLoader("org.apache.ibatis"), "mybatis")).isEqualTo("MISSING_DEPENDENCY");
        // A present Java API with the wrong signature must never be called compatible.
        String[] original = CaptureConditions.PROBES.get("jdbc");
        try {
            CaptureConditions.PROBES.put("jdbc", new String[]{"java.sql.Connection#commit(java.lang.String)"});
            assertThat(CaptureConditions.state(enabled(), loader, "jdbc")).isEqualTo("INCOMPATIBLE");
        } finally { CaptureConditions.PROBES.put("jdbc", original); }
    }
    @Test void statesReflectInstallationAndRuntimeFailure() {
        CaptureIntegrationRegistry registry = new CaptureIntegrationRegistry(enabled(), loader);
        assertThat(registry.snapshot()).containsEntry("jdbc", "NO_INSTANCE");
        registry.installed("jdbc"); assertThat(registry.snapshot()).containsEntry("jdbc", "ENABLED");
        registry.degraded("jdbc"); registry.installed("jdbc");
        assertThat(registry.snapshot()).containsEntry("jdbc", "DEGRADED");
        CaptureIntegrationRegistry disabled = new CaptureIntegrationRegistry(new MockEnvironment(), loader);
        disabled.installed("jdbc");
        assertThat(disabled.snapshot().values()).containsOnly("DISABLED");
    }
}
