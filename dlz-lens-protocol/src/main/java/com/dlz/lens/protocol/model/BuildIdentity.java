package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/** Identifies the code/environment revision that produced an observation. */
@Getter
@Setter
public class BuildIdentity implements Serializable {
    private static final long serialVersionUID = 1L;
    private String buildId;
    private String appName;
    private String version;
    private String gitCommit;
    private String environment;
    private long startedAt;
    private double confidence;

    public BuildIdentity() {}

}
