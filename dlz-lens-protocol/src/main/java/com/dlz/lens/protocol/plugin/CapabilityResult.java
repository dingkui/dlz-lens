package com.dlz.lens.protocol.plugin;

import lombok.Getter;

/** A probe result describes prerequisites; AVAILABLE does not claim an installed adapter. */
public final class CapabilityResult {
    public enum State {
        AVAILABLE,
        DISABLED,
        MISSING_DEPENDENCY,
        INCOMPATIBLE
    }

    @Getter private final State state;
    @Getter private final String reason;

    public CapabilityResult(State state, String reason) {
        this.state = java.util.Objects.requireNonNull(state);
        this.reason = reason;
    }

    public boolean isAvailable() {
        return state == State.AVAILABLE;
    }
}
