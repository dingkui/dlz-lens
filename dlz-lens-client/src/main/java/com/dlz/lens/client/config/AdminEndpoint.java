package com.dlz.lens.client.config;

import java.net.URI;

/**
 * Admin 服务地址规范化工具：把用户配置的 Console 基础地址解析为事件上报端点。
 *
 * <p>用途与规则：</p>
 * <ul>
 *   <li>只允许 http/https 协议，且必须含 host；</li>
 *   <li>拒绝携带 userInfo（凭据）、query、fragment 的 URL，避免凭据/参数混入端点；</li>
 *   <li>路径为空或 "/" 时默认使用 {@code /lens}；其他路径去掉末尾多余斜杠；</li>
 *   <li>路径不能以 {@code /api} 结尾或包含 {@code ..}，防止误把 API 地址或穿越路径当作基础地址；</li>
 *   <li>最终拼接 {@code <base>/api/ingest/v1/events} 并以 ASCII 形式返回。</li>
 * </ul>
 *
 * <p>非法输入统一抛出 {@link IllegalArgumentException}，并给出明确的配置提示。</p>
 */
public final class AdminEndpoint {
    /**
     * 解析并规范化上报端点 URL。
     *
     * @param value 配置的 Console 基础地址（如 {@code https://lens.example.com}）
     * @return 规范化后的事件上报端点
     * @throws IllegalArgumentException 地址非法时抛出
     */
    public static String resolve(String value) {
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme())
                            || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) throw new IllegalArgumentException();
            String path = uri.getPath();
            if (path == null || path.isEmpty() || "/".equals(path)) path = "/lens";
            else path = path.replaceAll("/+$", "");
            if (path.matches(".*/api(?:/.*)?") || path.contains(".."))
                throw new IllegalArgumentException();
            return new URI(
                            uri.getScheme(),
                            null,
                            uri.getHost(),
                            uri.getPort(),
                            path + "/api/ingest/v1/events",
                            null,
                            null)
                    .toASCIIString();
        } catch (Exception invalid) {
            throw new IllegalArgumentException(
                    "dlz.lens.server-url must be an HTTP(S) Console base URL without credentials,"
                        + " query, fragment or /api path");
        }
    }
}