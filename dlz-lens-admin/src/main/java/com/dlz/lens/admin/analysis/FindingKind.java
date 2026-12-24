package com.dlz.lens.admin.analysis;

/** Deterministic findings derived only from runtime evidence. */
public enum FindingKind {
    N_PLUS_ONE,
    REPEATED_QUERY,
    SLOW_SQL,
    SLOW_METHOD,
    SLOW_HTTP,
    SLOW_REDIS,
    REDIS_REPEATED_READ,
    TRANSACTION_RISK,
    LONG_TRANSACTION,
    ROLLBACK,
    ERROR
}
