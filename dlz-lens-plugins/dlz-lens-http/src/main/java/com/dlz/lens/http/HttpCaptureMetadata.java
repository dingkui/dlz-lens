package com.dlz.lens.http;

import com.dlz.lens.protocol.model.HttpDetails;
import com.dlz.lens.protocol.plugin.CaptureRecord;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP 采集元数据工具：把 HTTP 调用的“安全元信息”写入 {@link CaptureRecord}。
 *
 * <p>设计原则（最小采集）：</p>
 * <ul>
 *   <li>绝不读取、不保留请求体与响应体内容；</li>
 *   <li>只采集请求头白名单：{@code content-type}、{@code content-length}、{@code accept}，
 *       禁止采集 {@code Authorization}、{@code Cookie} 等敏感头；</li>
 *   <li>{@code content-length} 只当作“声明/已知长度”记录，不是实际传输字节数的测量值；</li>
 *   <li>请求头值会被截断到最多约 256 字符，避免超长头撑大上报数据。</li>
 * </ul>
 *
 * <p>跨 Spring 版本兼容：Spring 5/6 的 {@code HttpHeaders} 实现了 {@code Map}，而 Spring 7 不再实现
 * {@code Map}，改为提供 {@code asMultiValueMap()}。因此所有接收头部的方法参数类型为 {@code Object}，
 * 先按 Map 处理，失败时通过公开的 {@code asMultiValueMap()} 读取，保证同一份插件字节码可在
 * Spring 5/6/7 运行时使用。</p>
 *
 * <p>各 HTTP 适配器（RestTemplate / OkHttp / WebClient / Feign）共用本类，
 * 保证不同客户端采集到的事件结构一致。</p>
 */
final class HttpCaptureMetadata {
    /** 工具类，禁止实例化 */
    private HttpCaptureMetadata() { }

    /**
     * 记录请求侧元数据：方法、URL、白名单请求头与请求体字节数。
     *
     * @param record          采集记录
     * @param method          HTTP 方法（GET/POST 等）
     * @param url             请求 URL（调用方已截断到 2000 字符以内）
     * @param headers         原始请求头（Map 或 Spring 的 HttpHeaders）
     * @param knownBodyBytes  调用方已知的请求体字节数；小于 0 时回退读取 content-length 头
     */
    static void request(CaptureRecord record, String method, String url,
                        Object headers, long knownBodyBytes) {
        HttpDetails details = new HttpDetails();
        details.setMethod(method);
        details.setUrl(url);
        details.setRequestHeaders(safeHeaders(headers));
        details.setRequestBodyBytes(knownBodyBytes >= 0 ? knownBodyBytes : contentLength(details.getRequestHeaders()));
        record.setHttpDetails(details);
    }

    /**
     * 记录响应侧元数据：状态码、白名单响应头与响应体字节数。
     *
     * @param record  采集记录（若请求侧元数据不存在则直接忽略）
     * @param status  HTTP 状态码
     * @param headers 原始响应头（Map 或 Spring 的 HttpHeaders）
     */
    static void response(CaptureRecord record, int status, Object headers) {
        HttpDetails details = record.getHttpDetails();
        if (details == null) return;
        details.setStatusCode(status);
        details.setResponseHeaders(safeHeaders(headers));
        details.setResponseBodyBytes(contentLength(details.getResponseHeaders()));
    }

    /**
     * 仅更新状态码（例如连接失败时状态为 0）。
     *
     * @param record 采集记录
     * @param status HTTP 状态码
     */
    static void status(CaptureRecord record, int status) {
        if (record.getHttpDetails() != null) record.getHttpDetails().setStatusCode(status);
    }

    /**
     * 按白名单过滤并规范化请求/响应头。
     *
     * <p>头部名称统一转小写；只保留 content-type / content-length / accept；
     * 多个值用 ", " 拼接并限制总长度。无法解析时返回空 Map。</p>
     */
    private static Map<String, String> safeHeaders(Object headers) {
        Map<String, String> safe = new LinkedHashMap<>();
        Map<?, ?> source = headerMap(headers);
        if (source == null || source.isEmpty()) return safe;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() == null) continue;
            String name = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
            if (!"content-type".equals(name) && !"content-length".equals(name) && !"accept".equals(name)) continue;
            Object values = entry.getValue();
            if (values == null) continue;
            StringBuilder value = new StringBuilder();
            if (values instanceof Iterable) {
                for (Object item : (Iterable<?>) values) {
                    if (item == null) continue;
                    String text = String.valueOf(item);
                    if (value.length() > 0) value.append(", ");
                    value.append(text, 0, Math.min(text.length(), 256 - value.length()));
                    if (value.length() >= 254) break;
                }
            } else {
                String text = String.valueOf(values);
                value.append(text, 0, Math.min(text.length(), 256));
            }
            if (value.length() == 0) continue;
            safe.put(name, value.toString());
        }
        return safe;
    }

    /**
     * 将不同版本的头部对象统一转换为 Map 视图：
     * <ul>
     *   <li>OkHttp/Feign 的多值 Map 与 Spring 5/6 的 HttpHeaders 本身就是 {@code Map}；</li>
     *   <li>Spring 7 的 HttpHeaders 不再实现 Map，通过其公开的 {@code asMultiValueMap()} 读取；</li>
     *   <li>无法识别或反射失败时返回空 Map，绝不抛出异常影响业务。</li>
     * </ul>
     */
    private static Map<?, ?> headerMap(Object headers) {
        if (headers == null) return Collections.emptyMap();
        if (headers instanceof Map) return (Map<?, ?>) headers;
        try {
            Object map = org.springframework.http.HttpHeaders.class
                    .getMethod("asMultiValueMap").invoke(headers);
            if (map instanceof Map) return (Map<?, ?>) map;
        } catch (Throwable ignored) {
        }
        return Collections.emptyMap();
    }

    /**
     * 从已过滤的头部中解析 content-length；缺失或非法时返回 -1（表示未知）。
     */
    private static long contentLength(Map<String, String> headers) {
        try {
            return Math.max(-1, Long.parseLong(headers.get("content-length")));
        } catch (RuntimeException ignored) {
            return -1;
        }
    }
}
