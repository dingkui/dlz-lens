package com.dlz.lens.admin;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.security.DefaultCredential;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 打包默认凭据测试：验证仅实际生效的默认值告警、环境变量覆盖后不告警、自定义令牌不能与内置共用、默认端口与快速开始一致。
 */
@ExtendWith(OutputCaptureExtension.class)
class AdminPackagedDefaultsTest {

    @Test
    void warnOnlyForEffectiveDefaults(CapturedOutput output) {
        Properties packaged = packaged();
        LensAdminProperties config = new LensAdminProperties();
        String password = fallback(packaged, "dlz.lens.password", "DLZ_LENS_PASSWORD");
        String token = fallback(packaged, "dlz.lens.ingestion-token", "DLZ_LENS_TOKEN");
        String read = fallback(packaged, "dlz.lens.mcp.read-token", "DLZ_LENS_MCP_READ_TOKEN");
        config.setPassword(password);
        config.setIngestionToken(token);
        DefaultCredential.validateTokens(token, read);
        LensAdminConfiguration.warnOnPackagedCredentials(config, read);
        assertThat(output.getAll()).containsOnlyOnce("DLZ_LENS_PASSWORD")
                .containsOnlyOnce("DLZ_LENS_TOKEN").containsOnlyOnce("DLZ_LENS_MCP_READ_TOKEN")
                .doesNotContain(password, token, read);
    }

    @Test
    void onlyRemainingDefaultWarns(CapturedOutput output) {
        LensAdminProperties config = new LensAdminProperties();
        config.setPassword("custom-console-pass");
        config.setIngestionToken("custom-upload-token");
        String read = fallback(packaged(), "dlz.lens.mcp.read-token", "DLZ_LENS_MCP_READ_TOKEN");
        LensAdminConfiguration.warnOnPackagedCredentials(config, read);
        assertThat(output.getAll()).containsOnlyOnce("DLZ_LENS_MCP_READ_TOKEN")
                .doesNotContain("DLZ_LENS_PASSWORD", "DLZ_LENS_TOKEN", read);
    }

    @Test
    void overridesDoNotWarn(CapturedOutput output) {
        LensAdminProperties config = new LensAdminProperties();
        config.setPassword("custom-console-pass");
        config.setIngestionToken("custom-upload-token");
        LensAdminConfiguration.warnOnPackagedCredentials(config, "custom-mcp-token");
        LensAdminConfiguration.warnOnPackagedCredentials(config, "");
        assertThat(output.getAll()).doesNotContain("DLZ_LENS_");
    }

    @Test
    void rejectsSharedCustomToken() {
        assertThatThrownBy(() -> DefaultCredential.validateTokens("custom-token", "custom-token"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private String fallback(Properties packaged, String key, String variable) {
        String value = packaged.getProperty(key);
        String prefix = "${" + variable + ":";
        assertThat(value).startsWith(prefix).endsWith("}");
        return value.substring(prefix.length(), value.length() - 1);
    }

    @Test
    void packagedPortMatchesQuickStartDefault() {
        assertThat(packaged().getProperty("server.port")).isEqualTo("${DLZ_LENS_PORT:8090}");
    }

    private static Properties packaged() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties properties = yaml.getObject();
        assertThat(properties).isNotNull();
        return properties;
    }
}
