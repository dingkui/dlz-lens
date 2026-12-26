package com.dlz.lens.client.security;

import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.model.*;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.MaskedValue;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 默认脱敏器：对所有事件源执行保守、零依赖的数据清理策略，在进入异步采集队列之前调用。
 *
 * <p>设计思路：默认保留“诊断形状”而去除具体值，宁可少信息也不泄露敏感数据。主要规则：</p>
 * <ul>
 *   <li>SQL：开启字面量掩码后把字符串字面量与数字字面量替换为 {@code ?}（maskSqlLiterals），并清理敏感赋值、限长；</li>
 *   <li>HTTP：URL 清理用户凭据、query 参数值（保留参数名）与 fragment；只保留响应头白名单
 *       （content-type / content-length / accept）并再次脱敏；</li>
 *   <li>Redis：只保留命令名 + 掩码；key 指纹必须是 64 位十六进制，否则丢弃；</li>
 *   <li>MQ：只保留第一个 token + 掩码；</li>
 *   <li>参数：默认保留清理后的 SQL 绑定值，关闭 captureParameters 后输出 {@code [masked] xN}；
 *       {@code MaskedValue} 永远不还原真实值；captureBoundSql=true 时才回填并脱敏 bound SQL；</li>
 *   <li>异常图：最多 8 个节点；校验 parentIndex/relation 合法性，孤立节点降级为 root；消息、类型、栈帧
 *       字段都清理并限长，栈帧数受 maxStackFrames 限制；</li>
 *   <li>清理完成后调用 {@code clearParamArray()} 丢弃原始参数数组引用。</li>
 * </ul>
 *
 * <p>所有上限来自 {@link CaptureConfig}（maxSqlLength/maxParameterLength/maxUrlLength/maxErrorLength 等），
 * 超长时截断并追加 {@code ...}（仅在 length 判断可选时）。</p>
 */
public final class DefaultLensSanitizer implements LensSanitizer {

    public static final String MASK = "[masked]";

    private static final Pattern SQL_STRING = Pattern.compile("'(?:''|[^'])*'");
    private static final Pattern SQL_NUMBER = Pattern.compile("(?<![A-Za-z0-9_])[-+]?\\d+(?:\\.\\d+)?(?![A-Za-z0-9_])");
    private static final Pattern SENSITIVE_ASSIGNMENT = Pattern.compile(
            "(?i)([\\\"']?(?:password|passwd|pwd|secret|token|authorization|cookie|set-cookie|session(?:[-_]?id)?|api[-_]?key|access[-_]?key)[\\\"']?)(\\s*[:=]\\s*)(?:(?:Bearer|Basic)\\s+)?(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;&]+)");
    private static final Pattern URI_CREDENTIALS = Pattern.compile("(://)[^/@\\s]+@");
    private static final Pattern AUTH_CREDENTIALS = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[^\\s,;\\\"'<>]+");
    private static final Pattern URL_IN_MESSAGE = Pattern.compile("https?://[^\\s\\\"'<>]+");

    private final CaptureConfig config;

    public DefaultLensSanitizer(CaptureConfig config) {
        this.config = config;
    }

    @Override
    public void sanitize(CaptureRecord record) {
        if (record == null) return;

        ExecuteType type = record.getType();
        if (type == ExecuteType.HTTP) {
            record.setSql(sanitizeUrl(record.getSql()));
        } else if (type == ExecuteType.REDIS) {
            record.setSql(sanitizeRedis(record.getSql()));
        } else if (type == ExecuteType.MQ) {
            record.setSql(truncate(firstToken(record.getSql()) + " " + MASK, config.getMaxSqlLength()));
        } else {
            record.setSql(sanitizeSql(record.getSql()));
        }


        record.setRequestUrl(sanitizeUrl(record.getRequestUrl()));
        sanitizeParameters(record);
        record.setErrorMessage(sanitizeError(record.getErrorMessage()));
        sanitizeHttp(record.getHttpDetails());
        sanitizeExceptions(record);
        if (record.getRedisKeyFingerprint() != null
                && !record.getRedisKeyFingerprint().matches("[a-fA-F0-9]{64}")) {
            record.setRedisKeyFingerprint(null);
        }
        record.clearParamArray();
    }

    private void sanitizeHttp(HttpDetails http) {
        if (http == null) return;
        http.setUrl(sanitizeUrl(http.getUrl()));
        http.setMethod(truncate(redactAssignments(http.getMethod()), 16));
        http.setRequestHeaders(sanitizeMetadataHeaders(http.getRequestHeaders()));
        http.setResponseHeaders(sanitizeMetadataHeaders(http.getResponseHeaders()));
        http.setDurationScope("RESPONSE_HEADERS");
        http.setRequestBodyBytes(Math.max(-1, http.getRequestBodyBytes()));
        http.setResponseBodyBytes(Math.max(-1, http.getResponseBodyBytes()));
    }

    private Map<String, String> sanitizeMetadataHeaders(Map<String, String> headers) {
        Map<String, String> safe = new LinkedHashMap<>();
        if (headers == null) return safe;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() == null) continue;
            String name = entry.getKey().toLowerCase(Locale.ROOT);
            if ("content-type".equals(name) || "content-length".equals(name) || "accept".equals(name)) {
                safe.put(name, truncate(redactAssignments(entry.getValue()), Math.max(1, Math.min(256, config.getMaxParameterLength()))));
            }
        }
        return safe;
    }

    private void sanitizeExceptions(CaptureRecord record) {
        List<ExceptionDetail> input = record.getExceptionDetails();
        if (input == null) return;
        List<ExceptionDetail> safe = new ArrayList<>();
        Map<Integer, Integer> nodeIndices = new LinkedHashMap<>();
        int limit = Math.min(8, input.size());
        if (input.size() > limit) record.setExceptionTruncated(true);
        for (int i = 0; i < limit; i++) {
            ExceptionDetail detail = input.get(i);
            if (detail == null) { record.setExceptionTruncated(true); continue; }
            if (exceeds(detail.getType(), 256)) detail.setTruncated(true);
            detail.setType(sanitizeMetadata(detail.getType(), 256));
            int parent = detail.getParentIndex();
            Integer mappedParent = nodeIndices.get(parent);
            if (parent != -1 && mappedParent == null) {
                detail.setParentIndex(-1);
                detail.setRelation("root");
                detail.setTruncated(true);
            } else if (mappedParent != null) detail.setParentIndex(mappedParent);
            if (!"root".equals(detail.getRelation()) && !"cause".equals(detail.getRelation())
                    && !"suppressed".equals(detail.getRelation())) {
                detail.setRelation(detail.getParentIndex() < 0 ? "root" : "cause");
                detail.setTruncated(true);
            }
            String message = detail.getMessage();
            detail.setMessage(sanitizeError(message));
            if (exceeds(message, Math.max(1, Math.min(1000, config.getMaxErrorLength())))) {
                detail.setTruncated(true);
            }
            List<StackFrame> stack = detail.getStack();
            int maxFrames = Math.max(0, Math.min(40, config.getMaxStackFrames()));
            if (stack != null) {
                List<StackFrame> frames = new ArrayList<>();
                for (int frameIndex = 0; frameIndex < Math.min(stack.size(), maxFrames); frameIndex++) {
                    StackFrame frame = stack.get(frameIndex);
                    if (frame == null) { detail.setTruncated(true); continue; }
                    if (exceeds(frame.getClassName(), 256) || exceeds(frame.getMethodName(), 256)
                            || exceeds(frame.getFileName(), 256) || exceeds(frame.getFilePath(), 2000)) detail.setTruncated(true);
                    StackFrame clean = new StackFrame(sanitizeMetadata(frame.getClassName(), 256),
                            sanitizeMetadata(frame.getMethodName(), 256), sanitizeMetadata(frame.getFileName(), 256),
                            frame.getLineNumber() < -2 ? -1 : frame.getLineNumber());
                    clean.setFilePath(sanitizeMetadata(frame.getFilePath(), 2000));
                    if (frame.getLineNumber() < -2) detail.setTruncated(true);
                    frames.add(clean);
                }
                detail.setStack(frames);
                if (stack.size() > maxFrames) detail.setTruncated(true);
            }
            if (detail.isTruncated()) record.setExceptionTruncated(true);
            nodeIndices.put(i, safe.size());
            safe.add(detail);
        }
        record.setExceptionDetails(safe);
    }

    @Override
    public String sanitizeRequestUrl(String url) {
        return sanitizeUrl(url);
    }

    @Override
    public String sanitizeErrorMessage(String message) {
        return sanitizeError(message);
    }

    /** Redacts metadata without imposing the exception-message limit on SQL or URLs. */
    public String sanitizeMetadata(String value, int maxLength) {
        if (value == null) return null;
        Matcher matcher = URL_IN_MESSAGE.matcher(value);
        StringBuffer safe = new StringBuffer();
        while (matcher.find()) matcher.appendReplacement(safe, Matcher.quoteReplacement(sanitizeUrl(matcher.group())));
        matcher.appendTail(safe);
        String redacted = redactAssignments(URI_CREDENTIALS.matcher(safe.toString()).replaceAll("$1" + MASK + "@"));
        return truncate(AUTH_CREDENTIALS.matcher(redacted).replaceAll("$1 " + MASK), Math.max(1, maxLength));
    }

    private void sanitizeParameters(CaptureRecord record) {
        Object[] raw = record.getParamArray();
        List<SqlParameter> existing = record.getParameters();
        int count = raw != null ? raw.length : (existing == null ? 0 : existing.size());
        boolean capture = config.isCaptureParameters() && record.getType() != null && record.getType().isSql();
        List<SqlParameter> sanitized = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            Object value = raw != null ? raw[i] : existing.get(i).getValue();
            boolean alreadyMasked = value instanceof MaskedValue;
            String type = alreadyMasked
                    ? ((MaskedValue) value).getType()
                    : raw != null
                    ? (value == null ? "null" : value.getClass().getSimpleName())
                    : existing.get(i).getType();
            SqlParameter parameter = new SqlParameter();
            parameter.setType(type);
            parameter.setValue(capture && !alreadyMasked
                    ? sanitizeValue(value)
                    : MASK);
            sanitized.add(parameter);
        }

        record.setParameters(sanitized);
        record.setParams(count == 0 ? null : (capture
                ? renderValues(sanitized)
                : MASK + " x" + count));
        if (config.isCaptureBoundSql()) {
            String boundSql = record.getBoundSql();
            if (boundSql == null && raw != null && record.getSql() != null) {
                boundSql = SqlParameterBinder.bind(record.getSql(), raw);
            }
            record.setBoundSql(sanitizeSql(boundSql));
        } else {
            record.setBoundSql(null);
        }
    }

    private String renderValues(List<SqlParameter> parameters) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < parameters.size(); i++) {
            if (i > 0) out.append(", ");
            out.append(parameters.get(i).getValue());
        }
        return truncate(out.append(']').toString(), config.getMaxSqlLength());
    }

    private String sanitizeValue(Object value) {
        if (value == null) return null;
        if (value instanceof byte[]) return "[binary:" + ((byte[]) value).length + " bytes]";
        return truncate(redactAssignments(String.valueOf(value)), config.getMaxParameterLength());
    }

    private String sanitizeSql(String value) {
        if (value == null) return null;
        String sanitized = value;
        if (config.isMaskSqlLiterals()) {
            sanitized = SQL_STRING.matcher(sanitized).replaceAll("?");
            sanitized = SQL_NUMBER.matcher(sanitized).replaceAll("?");
        }
        return truncate(redactAssignments(sanitized), config.getMaxSqlLength());
    }

    private String sanitizeUrl(String value) {
        if (value == null) return null;
        value = URI_CREDENTIALS.matcher(value).replaceAll("$1" + MASK + "@");
        int fragment = value.indexOf('#');
        if (fragment >= 0) value = value.substring(0, fragment) + "#" + MASK;
        int query = value.indexOf('?');
        if (query < 0) return truncate(value, config.getMaxUrlLength());
        StringBuilder out = new StringBuilder(value.substring(0, query + 1));
        String[] pairs = value.substring(query + 1).split("&");
        for (int i = 0; i < pairs.length; i++) {
            if (i > 0) out.append('&');
            int equals = pairs[i].indexOf('=');
            out.append(equals < 0 ? pairs[i] : pairs[i].substring(0, equals)).append('=').append(MASK);
        }
        return truncate(out.toString(), config.getMaxUrlLength());
    }

    private String sanitizeRedis(String value) {
        if (value == null) return null;
        String command = firstToken(value).toUpperCase();
        return truncate(command + (command.isEmpty() ? "" : " " + MASK), config.getMaxSqlLength());
    }

    private String sanitizeError(String value) {
        return sanitizeMetadata(value, Math.max(1, Math.min(1000, config.getMaxErrorLength())));
    }

    private String redactAssignments(String value) {
        if (value == null) return null;
        Matcher matcher = SENSITIVE_ASSIGNMENT.matcher(value);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(1) + matcher.group(2) + MASK));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private String firstToken(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        int separator = trimmed.indexOf(' ');
        return separator < 0 ? trimmed : trimmed.substring(0, separator);
    }

    private String truncate(String value, int maxLength) {
        if (value == null || maxLength <= 0 || value.length() <= maxLength) return value;
        return value.substring(0, maxLength) + "...";
    }

    private boolean exceeds(String value, int maxLength) { return value != null && value.length() > maxLength; }
}
