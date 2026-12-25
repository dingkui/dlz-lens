package com.dlz.lens.admin.config;

import com.dlz.lens.protocol.model.BuildIdentity;

/**
 * Admin 侧构建身份探测：从配置版本、包实现版本、系统属性与构建元数据组装 buildId/版本/提交/环境，并提供可信度。
 */
public final class BuildIdentities {
    public static BuildIdentity detect(String appName, String configuredVersion) {
        BuildIdentity identity = new BuildIdentity();
        identity.setAppName(appName == null ? "default" : appName);
        identity.setVersion(
                firstNonBlank(
                        configuredVersion,
                        System.getProperty("dlz.lens.build.version"),
                        packageVersion(BuildIdentity.class)));
        identity.setGitCommit(
                firstNonBlank(
                        System.getProperty("dlz.lens.git.commit"),
                        System.getenv("GIT_COMMIT"),
                        System.getenv("COMMIT_SHA")));
        identity.setEnvironment(
                firstNonBlank(
                        System.getProperty("dlz.lens.environment"),
                        System.getenv("SPRING_PROFILES_ACTIVE"),
                        "default"));
        identity.setStartedAt(System.currentTimeMillis());
        String revision = firstNonBlank(identity.getGitCommit(), identity.getVersion(), "dev");
        identity.setBuildId(
                identity.getAppName() + ":" + revision + ":" + identity.getEnvironment());
        identity.setConfidence(
                identity.getGitCommit() != null ? 1.0 : identity.getVersion() != null ? 0.8 : 0.4);
        return identity;
    }

    private static String packageVersion(Class<?> type) {
        Package pkg = type.getPackage();
        return pkg == null ? null : pkg.getImplementationVersion();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values)
            if (value != null && !value.trim().isEmpty()) return value.trim();
        return null;
    }
}
