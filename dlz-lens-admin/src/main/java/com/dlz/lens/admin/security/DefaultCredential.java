package com.dlz.lens.admin.security;

import org.slf4j.Logger;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

/** Compare effective credentials against the bundled YAML, before environment overrides. */
public enum DefaultCredential {
    PASSWORD("password", "DLZ_LENS_PASSWORD", "控制台登录密码"),
    INGESTION("ingestion-token", "DLZ_LENS_TOKEN", "客户端上报 Token"),
    MCP_READ("mcp.read-token", "DLZ_LENS_MCP_READ_TOKEN", "MCP 只读 Token");

    private final String variable;
    private final String label;
    private final String fallback;

    DefaultCredential(String key, String variable, String label) {
        this.variable = variable;
        this.label = label;
        String raw = Packaged.YAML.getProperty("dlz.lens." + key, "");
        String prefix = "${" + variable + ":";
        fallback = raw.startsWith(prefix) && raw.endsWith("}")
                ? raw.substring(prefix.length(), raw.length() - 1) : raw;
    }

    private static class Packaged {
        static final Properties YAML = load();

        private static Properties load() {
            YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
            yaml.setResources(new ClassPathResource("application.yml"));
            return yaml.getObject();
        }
    }

    private boolean matches(String actual) {
        return !fallback.isBlank() && fallback.equals(actual);
    }

    public void warnIfDefault(Logger log, String actual) {
        if (matches(actual)) {
            log.warn("[dlz-lens] {}仍为默认值，请修改环境变量 {} 并重启 Admin。", label, variable);
        }
    }

    public static void validateTokens(String ingestion, String read) {
        if (!read.isBlank() && read.equals(ingestion)
                && !(INGESTION.matches(ingestion) && MCP_READ.matches(read))) {
            throw new IllegalArgumentException("MCP read-token must differ from ingestion token");
        }
    }
}
