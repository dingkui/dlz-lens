package com.dlz.lens.http;

import com.dlz.lens.protocol.model.HttpDetails;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Captures an allowlist of protocol metadata. Never touches a body or authorization/cookie headers. */
final class HttpCaptureMetadata {
    private HttpCaptureMetadata() { }

    static void request(CaptureRecord record, String method, String url,
                        Map<String, ? extends Collection<String>> headers, long knownBodyBytes) {
        HttpDetails details = new HttpDetails();
        details.setMethod(method);
        details.setUrl(url);
        details.setRequestHeaders(safeHeaders(headers));
        details.setRequestBodyBytes(knownBodyBytes >= 0 ? knownBodyBytes : contentLength(details.getRequestHeaders()));
        record.setHttpDetails(details);
    }

    static void response(CaptureRecord record, int status, Map<String, ? extends Collection<String>> headers) {
        HttpDetails details = record.getHttpDetails();
        if (details == null) return;
        details.setStatusCode(status);
        details.setResponseHeaders(safeHeaders(headers));
        details.setResponseBodyBytes(contentLength(details.getResponseHeaders()));
    }

    static void status(CaptureRecord record, int status) {
        if (record.getHttpDetails() != null) record.getHttpDetails().setStatusCode(status);
    }

    private static Map<String, String> safeHeaders(Map<String, ? extends Collection<String>> headers) {
        Map<String, String> safe = new LinkedHashMap<>();
        if (headers == null) return safe;
        for (Map.Entry<String, ? extends Collection<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null) continue;
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            if (!"content-type".equals(name) && !"content-length".equals(name) && !"accept".equals(name)) continue;
            Collection<String> values = entry.getValue();
            if (values == null || values.isEmpty()) continue;
            StringBuilder value = new StringBuilder();
            for (String item : values) {
                if (item == null) continue;
                if (value.length() > 0) value.append(", ");
                value.append(item, 0, Math.min(item.length(), 256 - value.length()));
                if (value.length() >= 254) break;
            }
            safe.put(name, value.toString());
        }
        return safe;
    }

    private static long contentLength(Map<String, String> headers) {
        try {
            return Math.max(-1, Long.parseLong(headers.get("content-length")));
        } catch (RuntimeException ignored) {
            return -1;
        }
    }
}
