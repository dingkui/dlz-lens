package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.feature.SqlDigest;
import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.ExecuteType;

import java.net.URI;
import java.util.Locale;

/**
 * 默认事件归一化器（隐私保护配置）：把原始事件转换为确定性的规范化 token。
 *
 * <p>设计原则：参数值、URL 动态段、SQL 字面量等具体值绝不进入路径身份；同一模式的请求得到相同 token，不同动态值不拆分 Story Type。输出同时保留展示用 token 与用于 Story 身份的高基数变体剔除 token。</p>
 */
public class DefaultEventNormalizer implements EventNormalizer {
    public static final String VERSION = "default-v3";

    @Override public String version() { return VERSION; }

    @Override
    public String normalize(SqlRecord record) {
        return normalizeEvent(record).getToken();
    }

    @Override
    public NormalizedEvent normalizeEvent(SqlRecord record) {
        if (record == null) return new NormalizedEvent("UNKNOWN", "UNKNOWN");
        if (record.getType() == ExecuteType.LOG) {
            String token = "LOG|" + upper(record.getOperationType(), "INFO") + "|"
                    + normalizeLogTemplate(record.getSql());
            return event(token, token, record);
        }
        if (record.getType() == ExecuteType.HTTP || "HTTP".equalsIgnoreCase(record.getOperationType())) {
            if (record.getFrameworkRouteTemplate() != null) {
                String owner = value(record.getFrameworkOwner());
                if (record.getFrameworkMethod() != null && !record.getFrameworkMethod().isEmpty()) {
                    owner += "." + record.getFrameworkMethod();
                }
                String token = "HTTP|" + upper(record.getRequestMethod(), "HTTP") + "|"
                        + owner + "|" + normalizePath(record.getFrameworkRouteTemplate());
                return event(token, token, record);
            }
            String token = normalizeHttp(record.getSql());
            return event(token, token, record);
        }
        if (record.getType() != null && record.getType().isSql() || looksLikeSql(record.getOperationType())) {
            String operation = upper(record.getOperationType(), "SQL");
            String exact = SqlDigest.normalizeForFingerprint(value(record.getSql()));
            String semantic = SqlDigest.normalizeForStoryIdentity(value(record.getSql()), operation);
            String token = "SQL|" + operation + "|" + exact;
            String identity = "SQL|" + operation + "|" + semantic;
            String queryVariantId = null;
            String queryVariantSignature = null;
            if ("SELECT".equals(operation) && !exact.isEmpty()) {
                queryVariantId = "qv_" + StoryCompiler.hash(identity + "|" + exact);
                queryVariantSignature = SqlDigest.queryVariantSignature(record.getSql());
            }
            NormalizedEvent withResult = event(token, identity, record);
            return new NormalizedEvent(withResult.getToken(), withResult.getIdentityToken(),
                    queryVariantId, queryVariantSignature);
        }
        if (record.getType() == ExecuteType.TX || isTx(record.getOperationType())) {
            String token = "TX|" + upper(record.getOperationType(), "TX");
            return event(token, token, record);
        }
        String token = upper(record.getType() == null ? null : record.getType().name(), "IO") + "|"
                + upper(record.getOperationType(), "OTHER") + "|" + normalizeLooseTarget(record.getSql());
        return event(token, token, record);
    }

    private NormalizedEvent event(String token, String identityToken, SqlRecord record) {
        if (record == null || record.isSuccess()) return new NormalizedEvent(token, identityToken);
        String error = normalizeErrorType(record.getErrorType());
        String suffix = "|RESULT:ERROR:" + error;
        return new NormalizedEvent(token + suffix, identityToken + suffix);
    }

    private String normalizeErrorType(String errorType) {
        String value = errorType == null || errorType.trim().isEmpty() ? "UNKNOWN" : errorType.trim();
        int packageSeparator = value.lastIndexOf('.');
        if (packageSeparator >= 0) value = value.substring(packageSeparator + 1);
        return value.replaceAll("[^A-Za-z0-9_$]", "_").toUpperCase(Locale.ROOT);
    }

    private String normalizeHttp(String raw) {
        String input = value(raw).trim();
        String method = "HTTP";
        String url = input;
        int space = input.indexOf(' ');
        if (space > 0) {
            method = input.substring(0, space).toUpperCase(Locale.ROOT);
            url = input.substring(space + 1).trim();
        }
        try {
            URI uri = URI.create(url);
            String authority = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            if (port > 0 && port != 80 && port != 443) authority += ":" + port;
            return "HTTP|" + method + "|" + authority + normalizePath(uri.getPath());
        } catch (RuntimeException ignored) {
            int query = url.indexOf('?');
            return "HTTP|" + method + "|" + normalizePath(query >= 0 ? url.substring(0, query) : url);
        }
    }

    public static String normalizePath(String path) {
        if (path == null || path.isEmpty()) return "/";
        String[] parts = path.replace('\\', '/').split("/");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (part.matches("\\{[^/{}]+}")) out.append("/{var}");
            else out.append('/').append(isIdentifier(part) ? "{id}" : part.toLowerCase(Locale.ROOT));
        }
        return out.length() == 0 ? "/" : out.toString();
    }

    private static boolean isIdentifier(String value) {
        return value.matches("[0-9]+")
                || value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,}")
                || value.matches("[0-9a-fA-F]{16,}")
                || value.matches("(?i)(?=.{16,}$)(?=.*[0-9])[a-z0-9_-]+")
                || value.matches("(?i)(?=.{8,}$)(?=.*[0-9])[a-z]{2,12}[-_][a-z0-9_-]+");
    }

    private String normalizeLooseTarget(String value) {
        if (value == null) return "";
        String result = normalizeDynamicValues(value);
        return result.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeLogTemplate(String value) {
        if (value == null) return "";
        String result = normalizeDynamicValues(value.replaceAll("\\{\\}", "?"));
        return result.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeDynamicValues(String input) {
        return input.replaceAll("(?i)\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b", "?")
                .replaceAll("(?i)\\b[0-9a-f]{16,}\\b", "?")
                .replaceAll("'[^']*'", "?")
                .replaceAll("\\b[-+]?\\d+(?:\\.\\d+)?\\b", "?");
    }

    private boolean looksLikeSql(String op) {
        if (op == null) return false;
        String value = op.toUpperCase(Locale.ROOT);
        return value.equals("SELECT") || value.equals("INSERT") || value.equals("UPDATE") || value.equals("DELETE")
                || value.equals("SQL") || value.equals("OTHER_SQL");
    }

    private boolean isTx(String op) {
        if (op == null) return false;
        String value = op.toUpperCase(Locale.ROOT);
        return value.startsWith("BEGIN") || value.startsWith("COMMIT") || value.startsWith("ROLLBACK");
    }

    private String upper(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value.toUpperCase(Locale.ROOT);
    }
    private String value(String value) { return value == null ? "" : value; }
}
