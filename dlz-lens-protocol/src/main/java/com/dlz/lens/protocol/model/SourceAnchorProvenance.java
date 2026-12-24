package com.dlz.lens.protocol.model;

/** How a source anchor was discovered. */
public enum SourceAnchorProvenance {
    STACK_TRACE,
    REQUEST_HANDLER,
    MYBATIS_STATEMENT,
    FEIGN_METADATA,
    LOGGING_EVENT,
    RESOURCE_INDEX,
    HEURISTIC
}
