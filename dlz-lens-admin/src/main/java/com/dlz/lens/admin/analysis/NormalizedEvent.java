package com.dlz.lens.admin.analysis;

import lombok.Getter;

/**
 * 规范化事件模型：同时保存展示用 token 与 Story 身份 token。
 *
 * <p>精确 token 保留用于诊断，身份 token 可刻意移除高基数查询变体，从而让行为指纹稳定；两者分离避免展示需要与路径身份耦合。</p>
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
