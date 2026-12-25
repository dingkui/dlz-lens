package com.dlz.lens.admin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Admin 访问策略测试：缺少密码/接收令牌或不安全本地模式时拒绝启动。
 */
class LensAdminAccessPolicyTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LensAdminConfiguration.class)
            .withPropertyValues("dlz.lens.username=lens");

    @Test
    void missingPasswordPreventsStartup() {
        runner.withPropertyValues("dlz.lens.ingestion-token=agent-token")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("dlz-lens-admin requires DLZ_LENS_PASSWORD / dlz.lens.password before startup"));
    }

    @Test
    void missingAgentTokenPreventsStartup() {
        runner.withPropertyValues("dlz.lens.password=admin-password")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("dlz-lens-admin requires DLZ_LENS_TOKEN / dlz.lens.ingestion-token before startup"));
    }

    @Test
    void insecureConsoleModePreventsStartup() {
        runner.withPropertyValues("dlz.lens.password=admin-password",
                        "dlz.lens.ingestion-token=agent-token",
                        "dlz.lens.insecure-local-mode=true")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("dlz-lens-admin requires authenticated Console access; insecure-local-mode must be false"));
    }
}
