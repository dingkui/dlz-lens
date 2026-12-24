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

/** Raw keys, values, command arguments and result bodies never enter a record. */
final class RedisCommandEvidence {
    static final ThreadLocal<Boolean> IN_COMMAND = new ThreadLocal<>();
    private static final byte[] SALT = new byte[32];
    static { new SecureRandom().nextBytes(SALT); }

    private RedisCommandEvidence() {}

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

    static String command(String operation, Object[] args) {
        String command = operation;
        if ("execute".equals(operation) && args != null && args.length > 0 && args[0] instanceof String)
            command = (String) args[0];
        command = command.toUpperCase(Locale.ROOT);
        return command.matches("[A-Z][A-Z0-9._]{0,40}") ? command : "COMMAND";
    }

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

    static void finishResult(CaptureService collector, CaptureRecord record, long started, Throwable failure, Object result) {
        if (record != null && failure == null && result == null
                && ("BLPOP".equals(record.getOperationType()) || "BRPOP".equals(record.getOperationType()))
                && record.getTags() != null && !record.getTags().contains("REDIS_QUEUED"))
            record.addTag("REDIS_NULL_RESULT");
        finish(collector, record, started, failure);
    }

    static void finish(CaptureService collector, CaptureRecord record, long started, Throwable failure) {
        if (record == null) return;
        try { collector.finish(record, started, failure == null, failure); } catch (Throwable ignored) { if (collector != null) collector.captureFailed("redis");}
    }
}
