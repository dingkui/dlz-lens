package com.dlz.lens.client.security;

import com.dlz.lens.protocol.plugin.CaptureRecord;

/**
 * 脱敏器接口：在采集记录跨出业务线程/进入异步队列之前执行数据清理。
 *
 * <p>实现必须保证：不抛出异常（或由调用方兜底）、幂等、输出满足最大长度与隐私约束。
 * 默认实现为 {@link DefaultLensSanitizer}。</p>
 */
public interface LensSanitizer {
    /** 原地清理记录中的所有敏感/超长内容与内部临时字段 */
    void sanitize(CaptureRecord record);

    /** 清理请求 URL（去除凭据、query 参数值与 fragment） */
    String sanitizeRequestUrl(String url);

    /** 清理错误消息（去除 URL 凭据、Authorization 凭据、敏感赋值并截断） */
    String sanitizeErrorMessage(String message);
}