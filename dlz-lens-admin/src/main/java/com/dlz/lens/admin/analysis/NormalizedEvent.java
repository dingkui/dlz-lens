package com.dlz.lens.admin.analysis;

import lombok.Getter;

/**
 * One normalized runtime event with separate presentation and Story identity material.
 * The exact token remains available for diagnostics while the identity token may deliberately
 * remove high-cardinality query variants.
 */
@Getter
public final class NormalizedEvent {
    private final String token;
    private final String identityToken;
    private final String queryVariantId;
    private final String queryVariantSignature;

    public NormalizedEvent(String token, String identityToken) {
        this(token, identityToken, null, null);
    }

    public NormalizedEvent(String token, String identityToken,
                           String queryVariantId, String queryVariantSignature) {
        this.token = token == null ? "UNKNOWN" : token;
        this.identityToken = identityToken == null ? this.token : identityToken;
        this.queryVariantId = queryVariantId;
        this.queryVariantSignature = queryVariantSignature;
    }

}
