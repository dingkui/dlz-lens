package com.dlz.lens.protocol.model;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/** HTTP evidence captured without reading or retaining request/response bodies. */
@Getter
@Setter
public class HttpDetails implements Serializable {
    private static final long serialVersionUID = 1L;
    private String method;
    private String url;
    private int statusCode;
    private Map<String, String> requestHeaders = new LinkedHashMap<>();
    private Map<String, String> responseHeaders = new LinkedHashMap<>();
    private long requestBodyBytes = -1;
    private long responseBodyBytes = -1;
    private String durationScope = "RESPONSE_HEADERS";

    /** Zero means no response status was available, e.g. a connection failure. */
    /** Declared/known length, or -1 when unavailable; this is not a measured transfer size. */
}
