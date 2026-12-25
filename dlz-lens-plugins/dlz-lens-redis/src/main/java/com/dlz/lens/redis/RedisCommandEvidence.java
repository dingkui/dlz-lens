package com.dlz.lens.redis;

import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Redis 命令证据构造工具：Spring Data Redis 与原生 Lettuce 两种适配器共用的命令采集逻辑。
 *
 * <p>设计思路（隐私优先 + 轻量）：</p>
 * <ul>
 *   <li><b>永不记录原始 key、value、命令参数和返回体</b>：只记录规范化后的命令名（如 GET / HGET），
 *       以及单个 key 的加盐 HMAC-SHA256 指纹（{@code redisKeyFingerprint}），用于识别“重复访问同一个 key”
 *       而不泄露 key 内容；盐在 JVM 启动时随机生成，不跨进程可关联；</li>
 *   <li>多 key 命令（如 MGET）无法证明是对同一个 key 的重复访问，指纹直接返回 null；</li>
 *   <li>防重入：{@link #IN_COMMAND} ThreadLocal 标记“当前线程正在采集 Redis 命令”，
 *       避免适配器所在调用链内部再触发一次采集；</li>
 *   <li>阻塞命令（BLPOP/BRPOP 等）记录参数中的超时秒数为 {@code REDIS_WAIT_MS=} 标签，
 *       供协议层 {@code exceedsSlowThreshold} 扣除等待时间后判定真实慢命令；</li>
 *   <li>队列模式（pipeline/queueing）打 {@code REDIS_QUEUED} 标签；BLPOP/BRPOP 返回 null 且非队列模式时打
 *       {@code REDIS_NULL_RESULT} 标签；</li>
 *   <li>采集被抑制、未启动或参数非法时返回 null，调用方据此跳过采集；任何异常只上报 {@code captureFailed("redis")}。</li>
 * </ul>
 */
final class RedisCommandEvidence {
    /** 当前线程是否正处于 Redis 命令采集内（防重入） */
    static final ThreadLocal<Boolean> IN_COMMAND = new ThreadLocal<>();
    /** 进程级随机盐，用于 key 的单向指纹计算（不持久化、不输出） */
    private static final byte[] SALT = new byte[32];
    static { new SecureRandom().nextBytes(SALT); }

    /** 工具类，禁止实例化 */
    private RedisCommandEvidence() {}

    /**
     * 开始一次 Redis 命令采集：创建记录并填充命令名、数据源、等待时长标签与 key 指纹。
     *
     * @param collector 采集服务
     * @param operation 适配器方法名（如 get/set/execute）；execute 时取 args[0] 作为真实命令名
     * @param args      调用参数
     * @return 采集记录；未启动、被抑制、重入或异常时返回 null
     */
    static CaptureRecord begin(CaptureService collector, String operation, Object[] args) {
        try {
            if (collector == null || !collector.isStarted() || CaptureContexts.isSuppressed()
                    || Boolean.TRUE.equals(IN_COMMAND.get())) return null;
            String command = command(operation, args);
            CaptureRecord record = collector.newRecord(ExecuteType.REDIS, command, 2);
            record.setOperationType(command);
            record.setDataSourceName("redis");
            if (record.blockingRedisCommand() && !"execute".equals(operation)
                    && args != null && args.length > 0 && args[0] instanceof Number) {
                double seconds = ((Number) args[0]).doubleValue();
                if (seconds >= 0 && Double.isFinite(seconds))
                    record.addTag("REDIS_WAIT_MS=" + Math.round(seconds * 1000));
            }
            int keyIndex = "execute".equals(operation) ? 1 : 0;
            if (collector.isRecordCaptureEnabled(record) && args != null && args.length > keyIndex)
                record.setRedisKeyFingerprint(fingerprint(args[keyIndex]));
            return record;
        } catch (Throwable ignored) { if (collector != null) collector.captureFailed("redis"); return null; }
    }

    /**
     * 规范化命令名：execute 时取第一个参数作为命令名，统一转大写；
     * 校验格式（1~41 位大写字母/数字/点/下划线），非法时归为 "COMMAND" 防止任意字符串进入事件字段。
     */
    static String command(String operation, Object[] args) {
        String command = operation;
        if ("execute".equals(operation) && args != null && args.length > 0 && args[0] instanceof String)
            command = (String) args[0];
        command = command.toUpperCase(Locale.ROOT);
        return command.matches("[A-Z][A-Z0-9._]{0,40}") ? command : "COMMAND";
    }

    /**
     * 计算单个 key 的加盐单向指纹（十六进制 HMAC-SHA256）。
     * 支持 byte[]、单元素 byte[][]、String、ByteBuffer；多 key 或其他类型返回 null。
     */
    static String fingerprint(Object key) {
        byte[] bytes;
        if (key instanceof byte[]) bytes = (byte[]) key;
        else if (key instanceof byte[][]) {
            byte[][] keys = (byte[][]) key;
            if (keys.length != 1) return null; // Multi-key commands cannot prove a repeated read of one key.
            bytes = keys[0];
        } else if (key instanceof String) bytes = ((String) key).getBytes(StandardCharsets.UTF_8);
        else if (key instanceof ByteBuffer) {
            ByteBuffer buffer = ((ByteBuffer) key).duplicate();
            bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
        } else return null;
        if (bytes == null) return null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SALT, "HmacSHA256"));
            byte[] digest = mac.doFinal(bytes);
            char[] hex = new char[64];
            String digits = "0123456789abcdef";
            for (int i = 0; i < digest.length; i++) {
                hex[i * 2] = digits.charAt((digest[i] & 0xff) >>> 4);
                hex[i * 2 + 1] = digits.charAt(digest[i] & 15);
            }
            return new String(hex);
        } catch (Exception ignored) { return null; }
    }

    /**
     * 带结果语义的结束方法：BLPOP/BRPOP 成功返回 null 且非队列模式时补充 REDIS_NULL_RESULT 标签（表示等待超时），
     * 其余情况直接委托 {@link #finish}。
     */
    static void finishResult(CaptureService collector, CaptureRecord record, long started, Throwable failure, Object result) {
        if (record != null && failure == null && result == null
                && ("BLPOP".equals(record.getOperationType()) || "BRPOP".equals(record.getOperationType()))
                && record.getTags() != null && !record.getTags().contains("REDIS_QUEUED"))
            record.addTag("REDIS_NULL_RESULT");
        finish(collector, record, started, failure);
    }

    /**
     * 结束采集并提交 finish；record 为 null 直接忽略，采集异常只上报降级。
     */
    static void finish(CaptureService collector, CaptureRecord record, long started, Throwable failure) {
        if (record == null) return;
        try { collector.finish(record, started, failure == null, failure); } catch (Throwable ignored) { if (collector != null) collector.captureFailed("redis");}
    }
}