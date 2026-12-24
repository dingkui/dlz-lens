package com.dlz.lens.admin.workspace;
import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.model.RequestTrace;
/** Preserve the agent build identity when replaying remote request evidence on a server. */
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
