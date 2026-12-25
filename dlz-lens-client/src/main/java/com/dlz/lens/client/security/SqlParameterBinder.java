package com.dlz.lens.client.security;

import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * SQL 参数回填工具：将 SQL 中的 {@code ?} 按顺序替换为格式化后的参数值，生成可执行 SQL 文本。
 *
 * <p>用于可选功能 {@code captureBoundSql}：在脱敏（maskSqlLiterals）之前由
 * {@link DefaultLensSanitizer} 调用，结果随后仍会经过 SQL 脱敏与长度截断。</p>
 *
 * <p>注意：仅适用于单线程调用（共享非线程安全 {@link SimpleDateFormat}）。</p>
 */
public class SqlParameterBinder {

    /** 日期格式化器（yyyy-MM-dd HH:mm:ss） */
    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    /**
     * 将参数绑定到 SQL 中。
     *
     * @param sql    带 ? 的原始 SQL
     * @param params 参数数组；任一为空时原样返回 SQL
     * @return 回填参数后的 SQL
     */
    public static String bind(String sql, Object[] params) {
        if (sql == null || params == null || params.length == 0) {
            return sql;
        }
        StringBuilder sb = new StringBuilder();
        int paramIdx = 0;
        boolean inString = false;
        char[] chars = sql.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (c == '\'') {
                inString = !inString;
                sb.append(c);
            } else if (c == '?' && !inString && paramIdx < params.length) {
                sb.append(formatParam(params[paramIdx++]));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * List 参数重载。
     */
    public static String bind(String sql, List<?> params) {
        if (params == null) return sql;
        return bind(sql, params.toArray());
    }

    /**
     * 按类型格式化参数：null -> NULL；String/Date/Timestamp/其他对象加单引号并转义单引号；
     * Boolean -> 1/0；Number 直接输出。
     */
    private static String formatParam(Object p) {
        if (p == null) {
            return "NULL";
        }
        if (p instanceof String) {
            return "'" + ((String) p).replace("'", "''") + "'";
        }
        if (p instanceof Date) {
            return "'" + DATE_FORMAT.format((Date) p) + "'";
        }
        if (p instanceof Timestamp) {
            return "'" + DATE_FORMAT.format((Date) p) + "'";
        }
        if (p instanceof Boolean) {
            return ((Boolean) p) ? "1" : "0";
        }
        if (p instanceof Number) {
            return p.toString();
        }
        return "'" + p.toString().replace("'", "''") + "'";
    }
}