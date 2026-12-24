package com.dlz.lens.admin.security;

import com.dlz.lens.admin.config.LensAdminProperties;

import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Console 统一访问控制规则，供 REST、Controller 和 WebSocket 共用。 */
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

    public boolean isAuthenticated(HttpSession session) {
        if (properties.isInsecureLocalMode()) return true;
        return properties.isAuthEnabled() && session != null
                && Boolean.TRUE.equals(session.getAttribute(SESSION_AUTH_KEY));
    }

    public boolean credentialsMatch(String username, String password) {
        if (!properties.isAuthEnabled()) return properties.isInsecureLocalMode();
        return constantTimeEquals(properties.getUsername(), username)
                && constantTimeEquals(properties.getPassword(), password);
    }

    public void markAuthenticated(HttpSession session) {
        if (session != null) session.setAttribute(SESSION_AUTH_KEY, Boolean.TRUE);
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
