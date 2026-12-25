package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.model.BuildIdentity;

/**
 * 证据构建身份工具：在服务端回放远端请求证据时保留 Agent 原始构建身份（trace 自带 buildId 与 fallback 匹配时优先使用原始值）。
 */
public final class TraceEvidenceSupport {
    private TraceEvidenceSupport() {}
    public static BuildIdentity buildFor(RequestTrace trace, BuildIdentity fallback) {
        if (trace.getBuildId() == null || trace.getBuildId().equals(fallback.getBuildId())) return fallback;
        BuildIdentity build = new BuildIdentity();
        build.setBuildId(trace.getBuildId()); build.setAppName(trace.getAppName());
        build.setVersion(trace.getBuildVersion()); build.setEnvironment(trace.getBuildEnvironment());
        return build;
    }
}
