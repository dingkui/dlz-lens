package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP 证据详情：在不读取、不保留请求/响应体内容的前提下采集的 HTTP 调用元信息。
 *
 * <p>仅记录方法、URL、状态码、头信息、报文体字节数等“元数据”，
 * 不会保存敏感的业务报文体，兼顾可观测性与隐私安全。</p>
 */
@Getter
@Setter
public class HttpDetails implements Serializable {
    private static final long serialVersionUID = 1L;
    /** HTTP 方法，如 GET/POST */
    private String method;
    /** 请求 URL（可能已脱敏） */
    private String url;
    /** 响应状态码；0 表示拿不到响应状态（例如连接失败） */
    private int statusCode;
    /** 请求头（有序 Map，便于展示） */
    private Map<String, String> requestHeaders = new LinkedHashMap<>();
    /** 响应头（有序 Map，便于展示） */
    private Map<String, String> responseHeaders = new LinkedHashMap<>();
    /** 请求体声明/已知的字节数，-1 表示不可用；并非实际传输量的精确测量值 */
    private long requestBodyBytes = -1;
    /** 响应体声明/已知的字节数，-1 表示不可用；并非实际传输量的精确测量值 */
    private long responseBodyBytes = -1;
    /** 耗时统计口径，默认统计到“收到响应头”为止（RESPONSE_HEADERS） */
    private String durationScope = "RESPONSE_HEADERS";

    /** Zero means no response status was available, e.g. a connection failure. */
    /** Declared/known length, or -1 when unavailable; this is not a measured transfer size. */
}