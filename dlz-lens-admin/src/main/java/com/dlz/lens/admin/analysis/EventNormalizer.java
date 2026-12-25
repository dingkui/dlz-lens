package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.SqlRecord;

/**
 * 版本化的确定性事件归一化 SPI。
 *
 * <p>归一化器版本号会进入 Story Revision，保证归一化规则变化可被识别与追踪；实现必须确定性、无外部状态。</p>
 */
public interface EventNormalizer {
    String version();
    String normalize(SqlRecord record);

    /**
     * Rich normalization result. Existing custom normalizers remain source compatible and use
     * their token for both presentation and identity until they opt into richer semantics.
     */
    default NormalizedEvent normalizeEvent(SqlRecord record) {
        String token = normalize(record);
        return new NormalizedEvent(token, token);
    }
}
