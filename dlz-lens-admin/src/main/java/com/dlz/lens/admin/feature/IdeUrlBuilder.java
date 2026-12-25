package com.dlz.lens.admin.feature;

import com.dlz.lens.protocol.model.CallerInfo;
import com.dlz.lens.protocol.model.MapperLocation;

/**
 * IDE 跳转 URL 构建器：把源码路径/行号或 Mapper XML 位置转换为 IDEA（idea:// 与 protocol 两种）或 VS Code 的跳转链接。
 *
 * <p>实现要点：对路径与参数做 URI 编码；原始绝对路径不直接暴露到不可信输出时由上层按隐私策略处理。</p>
 */
public class IdeUrlBuilder {

    /**
     * 构建 IDEA 跳转 URL（HTTP API 优先，失败回退到 jetbrains:// 协议）
     */
    public static String buildIdeaUrl(String sourcePath, int line) {
        if (sourcePath == null || sourcePath.trim().isEmpty() || line <= 0) return null;
        return "http://localhost:63342/api/file?file=" + encodeUri(sourcePath) + "&line=" + line;
    }

    /**
     * 构建 IDEA 协议 URL（直接拉起 IDE）
     */
    public static String buildIdeaProtocolUrl(String sourcePath, int line) {
        if (sourcePath == null || sourcePath.trim().isEmpty() || line <= 0) return null;
        return "jetbrains://idea/navigate/reference?project=&path="
                + encodeUri(sourcePath) + "&line=" + line;
    }

    /**
     * 构建 VS Code 跳转 URL
     */
    public static String buildVSCodeUrl(String sourcePath, int line) {
        if (sourcePath == null || sourcePath.trim().isEmpty() || line <= 0) return null;
        String path = sourcePath.replace('\\', '/');
        return "vscode://file/" + encodeUri(path).replace("%2F", "/").replace("%3A", ":") + ":" + line;
    }

    /**
     * 从 CallerInfo 构建跳转 URL（IDEA）
     */
    public static IdeJump buildForCaller(CallerInfo caller, String ideType) {
        if (caller == null) return null;
        String sourcePath = caller.getFilePath();
        int line = caller.getLineNumber();
        if (sourcePath == null || line <= 0) return null;

        IdeJump jump = new IdeJump();
        jump.filePath = sourcePath;
        jump.line = line;
        jump.className = caller.getClassName();
        jump.methodName = caller.getMethodName();
        if ("vscode".equalsIgnoreCase(ideType)) {
            jump.url = buildVSCodeUrl(sourcePath, line);
            jump.protocol = "vscode";
        } else {
            jump.url = buildIdeaUrl(sourcePath, line);
            jump.fallbackUrl = buildIdeaProtocolUrl(sourcePath, line);
            jump.protocol = "idea";
        }
        return jump;
    }

    /**
     * 从 MapperLocation 构建 XML 文件跳转
     */
    public static IdeJump buildForMapperXml(MapperLocation location, String ideType) {
        if (location == null || !location.hasXmlLocation()) return null;
        // XML 路径由 mybatis 模块填充绝对路径
        String path = location.getXmlResource();
        int line = location.getXmlLineNumber();
        if (line <= 0) return null;
        IdeJump jump = new IdeJump();
        jump.filePath = path;
        jump.line = line;
        jump.isXml = true;
        if ("vscode".equalsIgnoreCase(ideType)) {
            jump.url = buildVSCodeUrl(path, line);
            jump.protocol = "vscode";
        } else {
            jump.url = buildIdeaUrl(path, line);
            jump.fallbackUrl = buildIdeaProtocolUrl(path, line);
            jump.protocol = "idea";
        }
        return jump;
    }

    private static String encodeUri(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    /**
     * IDE 跳转信息
     */
    public static class IdeJump {
        public String protocol;
        public String url;
        public String fallbackUrl;
        public String filePath;
        public int line;
        public String className;
        public String methodName;
        public boolean isXml;
    }
}
