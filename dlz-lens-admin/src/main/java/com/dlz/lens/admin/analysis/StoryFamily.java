package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/** Stable entry-point family, independent of build version. */
@Getter
@Setter
public class StoryFamily implements Serializable {
    private static final long serialVersionUID = 1L;
    private String familyId;
    private String familyKey;
    private String appName;
    private String entryPoint;
    private String routeTemplate;
    private long typeCount;
    private long observationCount;
    private long firstSeen;
    private long lastSeen;

}
