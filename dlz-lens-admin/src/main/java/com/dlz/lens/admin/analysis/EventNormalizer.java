package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.SqlRecord;

/** Versioned deterministic event normalization SPI. */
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
