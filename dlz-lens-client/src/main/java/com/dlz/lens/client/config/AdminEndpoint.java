package com.dlz.lens.client.config;

import java.net.URI;

public final class AdminEndpoint {
    public static String resolve(String value) {
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme())
                            || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) throw new IllegalArgumentException();
            String path = uri.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) path = "/lens";
            else path = path.replaceAll("/+$", "");
            if (path.matches(".*/api(?:/.*)?") || path.contains(".."))
                throw new IllegalArgumentException();
            return new URI(
                            uri.getScheme(),
                            null,
                            uri.getHost(),
                            uri.getPort(),
                            path + "/api/ingest/v1/events",
                            null,
                            null)
                    .toASCIIString();
        } catch (Exception invalid) {
            throw new IllegalArgumentException(
                    "dlz.lens.server-url must be an HTTP(S) Console base URL without credentials,"
                        + " query, fragment or /api path");
        }
    }
}
