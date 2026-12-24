package com.dlz.lens.client.security;

import com.dlz.lens.protocol.plugin.CaptureRecord;

/** Sanitizes a record before it crosses the asynchronous collection boundary. */
public interface LensSanitizer {
    void sanitize(CaptureRecord record);
    String sanitizeRequestUrl(String url);
    String sanitizeErrorMessage(String message);
}
