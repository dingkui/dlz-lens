package com.dlz.lens.client.context;

import com.dlz.lens.protocol.model.BuildIdentity;

public final class BuildIdentities {
    public static BuildIdentity detect(String appName, String configuredVersion) {
        java.util.Properties metadata=new java.util.Properties();
        try (java.io.InputStream in=BuildIdentities.class.getResourceAsStream("/META-INF/lens-build.properties")) {
            if(in!=null) metadata.load(new java.io.InputStreamReader(in,java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException | IllegalArgumentException ignored) { metadata.clear(); }
        return detect(appName,configuredVersion,metadata);
    }

    static BuildIdentity detect(String appName,String configuredVersion,java.util.Properties metadata) {
        BuildIdentity identity = new BuildIdentity();
        identity.setAppName(appName == null ? "default" : appName);
        identity.setVersion(
                firstNonBlank(
                        System.getProperty("dlz.lens.build.version"),configuredVersion,
                        metadata.getProperty("version")));
        identity.setGitCommit(
                firstNonBlank(
                        System.getProperty("dlz.lens.git.commit"),
                        metadata.getProperty("gitCommit"),
                        System.getenv("GIT_COMMIT"),
                        System.getenv("COMMIT_SHA")));
        identity.setEnvironment(
                firstNonBlank(
                        System.getProperty("dlz.lens.environment"),
                        System.getenv("SPRING_PROFILES_ACTIVE"),
                        "default"));
        identity.setStartedAt(System.currentTimeMillis());
        String revision = firstNonBlank(identity.getGitCommit(), identity.getVersion(), "dev");
        boolean dirty=Boolean.parseBoolean(metadata.getProperty("dirty"));
        String buildNumber=metadata.getProperty("buildNumber","");
        if(buildNumber.matches("[a-zA-Z0-9_.-]{1,40}")) revision+="+"+buildNumber;
        if(dirty) revision+="+dirty";
        if(dirty || identity.getGitCommit()==null) revision+="."+BOOT;
        identity.setBuildId(
                identity.getAppName() + ":" + revision + ":" + identity.getEnvironment());
        identity.setConfidence(
                dirty ? 0.3 : identity.getGitCommit() != null ? 1.0 : identity.getVersion() != null ? 0.8 : 0.4);
        return identity;
    }

    private static final String BOOT=java.util.UUID.randomUUID().toString().substring(0,12);

    private static String firstNonBlank(String... values) {
        for (String value : values)
            if (value != null && !value.trim().isEmpty()) return value.trim();
        return null;
    }
}
