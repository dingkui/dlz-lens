package com.dlz.lens.admin.security;

import com.dlz.lens.admin.model.SqlRecord;

/** Sanitizes a record before it crosses the asynchronous collection boundary. */
public interface LensSanitizer {
    void sanitize(SqlRecord record);
    String sanitizeRequestUrl(String url);
    String sanitizeErrorMessage(String message);
}
