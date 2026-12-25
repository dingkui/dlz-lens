package com.dlz.lens.admin.feature;

import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * SQL 参数回填工具：把 SQL 中的 {@code ?} 按顺序替换为格式化后的参数值，生成可执行 SQL 文本（用于展示；与 client 模块同名工具各自独立）。
 */
public class SqlParameterBinder {

    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    /**
     * 将参数绑定到 SQL 中
     * @param sql 带 ? 的原始 SQL
     * @param params 参数数组
     * @return 可直接执行的 SQL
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
     * 从 List 参数绑定
     */
    public static String bind(String sql, List<?> params) {
        if (params == null) return sql;
        return bind(sql, params.toArray());
    }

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
