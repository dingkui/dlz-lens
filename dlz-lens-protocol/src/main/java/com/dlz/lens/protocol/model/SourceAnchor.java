package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * A source location with explicit semantic role and evidence quality.
 * Line numbers are navigation hints; stable identity uses class/method/resource.
 */
public class SourceAnchor implements Serializable {
    private static final long serialVersionUID = 1L;

    @Getter @Setter private SourceAnchorRole role;
    @Getter @Setter private SourceAnchorProvenance provenance;
    @Getter @Setter private String className;
    @Getter @Setter private String methodName;
    @Getter @Setter private String descriptor;
    @Getter @Setter private String fileName;
    @Getter @Setter private String filePath;
    @Getter @Setter private String repoRelativePath;
    @Getter @Setter private int lineNumber;
    @Getter @Setter private double confidence;
    @Getter @Setter private String selectionReason;

    public String stableKey() {
        String owner = className != null ? className : repoRelativePath;
        if (owner == null) owner = fileName;
        return value(role) + ":" + value(owner) + ":" + value(methodName) + ":" + value(descriptor);
    }

    private String value(Object value) { return value == null ? "" : String.valueOf(value); }

}
