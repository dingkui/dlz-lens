package com.dlz.lens.client.context;

import com.dlz.lens.protocol.model.BuildIdentity;

/**
 * 构建身份探测工具：组装应用名、版本、Git 提交、环境与 buildId，并给出可信度。
 *
 * <p>探测来源优先级：</p>
 * <ul>
 *   <li>版本：系统属性 {@code dlz.lens.build.version} → 配置版本 → classpath 下
 *       {@code /META-INF/lens-build.properties} 的 version；</li>
 *   <li>Git 提交：系统属性 {@code dlz.lens.git.commit} → 构建元数据 gitCommit → 环境变量
 *       GIT_COMMIT / COMMIT_SHA；</li>
 *   <li>环境：系统属性 {@code dlz.lens.environment} → 环境变量 SPRING_PROFILES_ACTIVE → "default"。</li>
 * </ul>
 *
 * <p>buildId 生成规则：{@code appName:revision:environment}；revision 优先取 Git 提交，
 * 其次版本，最后 "dev"；可附加构建号（需匹配安全字符格式）、脏标记 {@code +dirty}；
 * 当工作区脏或缺少 Git 提交时，附加进程级随机 BOOT 后缀以保证每次启动身份唯一。</p>
 *
 * <p>confidence：脏构建 0.3；有 Git 提交 1.0；仅有版本 0.8；都没有 0.4。</p>
 */
public final class BuildIdentities {
    /** 进程级随机启动标识（12 位），用于区分同一版本的不同运行实例构建身份 */
    private static final String BOOT=java.util.UUID.randomUUID().toString().substring(0,12);

    /**
     * 探测当前进程的构建身份（读取 classpath 构建元数据）。
     *
     * @param appName           应用名（null 视为 "default"）
     * @param configuredVersion 用户配置的版本（可为 null）
     * @return 构建身份
     */
    public static BuildIdentity detect(String appName, String configuredVersion) {
        java.util.Properties metadata=new java.util.Properties();
        try (java.io.InputStream in=BuildIdentities.class.getResourceAsStream("/META-INF/lens-build.properties")) {
            if(in!=null) metadata.load(new java.io.InputStreamReader(in,java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException | IllegalArgumentException ignored) { metadata.clear(); }
        return detect(appName,configuredVersion,metadata);
    }

    /**
     * 使用显式元数据探测构建身份（包级可见，便于测试注入）。
     *
     * @param appName           应用名
     * @param configuredVersion 配置版本
     * @param metadata          构建元数据（version、gitCommit、dirty、buildNumber 等键）
     * @return 构建身份
     */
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

    /** 返回第一个非空白并 trim 的值，全部为空返回 null */
    private static String firstNonBlank(String... values) {
        for (String value : values)
            if (value != null && !value.trim().isEmpty()) return value.trim();
        return null;
    }
}