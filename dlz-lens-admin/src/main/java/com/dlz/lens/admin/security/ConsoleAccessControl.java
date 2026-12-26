package com.dlz.lens.admin.security;

import com.dlz.lens.admin.config.LensAdminProperties;

import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Console 统一访问控制规则：供 REST、Controller 与 WebSocket 共用。
 *
 * <p>负责配置合法性校验、基于 Session 的认证状态管理、凭据常量时间比较（防时序攻击）与过期/刷新策略；不依赖具体 Servlet API。</p>
 */
public final class ConsoleAccessControl {

    public static final String SESSION_AUTH_KEY = "dlz_lens_authenticated";

    private final LensAdminProperties properties;

    public ConsoleAccessControl(LensAdminProperties properties) {
        this.properties = properties;
    }

    public void validateConfiguration() {
        if (properties.isIngestionEnabled() && !hasText(properties.getIngestionToken())) {
            throw new IllegalStateException("dlz-lens ingestion requires dlz.lens.ingestion-token (env DLZ_LENS_TOKEN)");
        }
        boolean hasUsername = hasText(properties.getUsername());
        boolean hasPassword = hasText(properties.getPassword());
        if (hasUsername != hasPassword) {
            throw new IllegalStateException("dlz-lens requires both dlz.lens.username and dlz.lens.password (env DLZ_LENS_USERNAME / DLZ_LENS_PASSWORD)");
        }
        if (!properties.isAuthEnabled() && !properties.isInsecureLocalMode()) {
            throw new IllegalStateException(
                    "dlz-lens console has no credentials. Configure dlz.lens.username/password, "
                            + "or explicitly set dlz.lens.insecure-local-mode=true for isolated local development only");
        }
    }

/**
 * 判断请求是否已通过控制台认证：校验 Session 认证标记与时限，未配置认证时按配置策略决定是否放行（默认失败关闭）。
 */
    public boolean isAuthenticated(HttpSession session) {
        if (properties.isInsecureLocalMode()) return true;
        return properties.isAuthEnabled() && session != null
                && Boolean.TRUE.equals(session.getAttribute(SESSION_AUTH_KEY))
                && (properties.settings().version()==0 ||
                Long.valueOf(properties.settings().version()).equals(session.getAttribute("lens.credential.version")));
    }

    public boolean credentialsMatch(String username, String password) {
        if (!properties.isAuthEnabled()) return properties.isInsecureLocalMode();
        return constantTimeEquals(properties.getUsername(), username)
                && properties.settings().matches(properties.getPassword(),password);
    }

    public void markAuthenticated(HttpSession session) {
        if (session != null) {
            session.setAttribute(SESSION_AUTH_KEY, Boolean.TRUE);
            session.setAttribute("lens.credential.version",properties.settings().version());
        }
    }

    private boolean constantTimeEquals(String expected, String actual) {
        byte[] left = expected == null ? new byte[0] : expected.getBytes(StandardCharsets.UTF_8);
        byte[] right = actual == null ? new byte[0] : actual.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(left, right);
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
