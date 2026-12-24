package com.dlz.lens.protocol.plugin;

import lombok.Getter;

/** Type-only parameter marker used when a collector intentionally never retains the value. */
@Getter
public final class MaskedValue {
    private final String type;

    private MaskedValue(String type) {
        this.type = type;
    }

    public static MaskedValue ofType(String type) {
        return new MaskedValue(type == null ? "unknown" : type);
    }

    public static MaskedValue of(Object value) {
        return new MaskedValue(value == null ? "null" : value.getClass().getSimpleName());
    }

}
