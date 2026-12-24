package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.config.AdminProcessingConfig;
import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.admin.security.DefaultLensSanitizer;
import com.dlz.lens.admin.analysis.DefaultEventNormalizer;
import com.dlz.lens.admin.model.RequestTrace;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/** Presentation policy for shareable investigation material; never exports execution SQL or absolute files. */
final class InvestigationPrivacy {
    private static final DefaultLensSanitizer SANITIZER = new DefaultLensSanitizer(new AdminProcessingConfig());
    private InvestigationPrivacy() {}

    static String text(String value) {
        if (value == null) return "";
        String safe = SANITIZER.sanitizeMetadata(value, 1000);
        // Imported metadata is untrusted. Paths belong in the local source navigator, not a shared report.
        return safe.replaceAll("(?i)(?:[a-z]:[\\\\/]|\\\\\\\\)[^\\s<>\"']+", "[local path]")
                .replaceAll("(?<![\\w:])/(?:[^\\s,;<>\"']+)", "[local path]")
                .replaceAll("[\\r\\n\\t]", " ");
    }

    static String identifier(String value) {
        String safe = text(value);
        return safe.matches("[A-Za-z0-9_.$<>\\[\\]-]{1,256}") ? safe : "unknown";
    }

    static String route(RequestTrace trace) {
        String path = trace.getRouteTemplate();
        if (path == null || path.trim().isEmpty()) path = trace.getRequestUrl();
        if (path == null || path.trim().isEmpty() || path.matches("(?i)^[a-z]:[\\\\/].*")) return "[route unavailable]";
        try {
            path = SANITIZER.sanitizeRequestUrl(path);
            if (path.contains("://")) path = URI.create(path).getPath();
            if (path == null || !path.startsWith("/")) return "[route unavailable]";
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            return DefaultEventNormalizer.normalizePath(path).replaceAll("[\\r\\n\\t|`<>]", "_");
        } catch (RuntimeException invalid) { return "[route unavailable]"; }
    }

    static Map<String, Object> source(SourceAnchor anchor) {
        if (anchor == null) return null;
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("className", identifier(anchor.getClassName()));
        source.put("methodName", identifier(anchor.getMethodName()));
        String name = anchor.getFileName();
        if (name != null) name = name.replace('\\', '/');
        if (name != null && name.contains("/")) name = name.substring(name.lastIndexOf('/') + 1);
        source.put("fileName", name != null && name.matches("[A-Za-z0-9_.-]{1,256}") ? name : null);
        source.put("lineNumber", Math.max(-1, anchor.getLineNumber()));
        source.put("confidence", anchor.getConfidence());
        return source;
    }

    static String markdown(Object value) {
        return text(String.valueOf(value == null ? "未确认" : value)).replace("\\", "\\\\")
                .replace("|", "\\|").replace("`", "'").replace("<", "&lt;").replace(">", "&gt;");
    }
}
