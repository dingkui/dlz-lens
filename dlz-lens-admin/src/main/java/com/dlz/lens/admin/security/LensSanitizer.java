package com.dlz.lens.admin.security;

import com.dlz.lens.admin.model.SqlRecord;

/**
 * Admin 侧脱敏器接口：对采集记录与展示文本进行清理，实现为 {@link DefaultLensSanitizer}。
 */
public interface LensSanitizer {
    void sanitize(SqlRecord record);
    String sanitizeRequestUrl(String url);
    String sanitizeErrorMessage(String message);
}
