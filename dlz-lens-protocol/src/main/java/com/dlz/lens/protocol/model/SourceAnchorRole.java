package com.dlz.lens.protocol.model;

/** The semantic role played by a source location in a runtime event. */
public enum SourceAnchorRole {
    BUSINESS_ORIGIN,
    DIRECT_CALLER,
    FRAMEWORK_OWNER,
    DEFINITION_SITE,
    EXECUTION_SITE
}
