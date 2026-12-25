package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * Story 家族：同一业务入口的稳定分组，独立于构建版本。
 *
 * <p>由应用、入口名、HTTP 方法与路由模板等确定；聚合统计 typeCount、observationCount 与首末观测时间。</p>
 */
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
