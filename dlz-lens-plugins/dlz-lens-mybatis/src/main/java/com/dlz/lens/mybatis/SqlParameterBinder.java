package com.dlz.lens.mybatis;

import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * SQL 参数回填工具：将 SQL 中的 {@code ?} 占位符按顺序替换为格式化后的参数值，生成可直接执行的 SQL 文本。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>单次扫描字符序列，跟踪单引号字符串状态，只在字符串外的 {@code ?} 处替换；</li>
 *   <li>字符串与日期加单引号，字符串内的单引号转义为两个单引号；null 输出 NULL；布尔输出 1/0；</li>
 *   <li>仅用于展示/调试用途（例如 SQL 日志），实际执行仍由 PreparedStatement 绑定参数；</li>
 *   <li>注意：类内共享 {@link SimpleDateFormat} 非线程安全，仅适合单线程调用场景。</li>
 * </ul>
 */
public class SqlParameterBinder {

    /** 日期格式化器（yyyy-MM-dd HH:mm:ss） */
    private static final SimpleDateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    /**
     * 将参数绑定到 SQL 中。
     *
     * @param sql    带 ? 的原始 SQL
     * @param params 参数数组；SQL 或参数为空时原样返回 SQL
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
     * List 参数重载：转为 Object[] 后复用 {@link #bind(String, Object[])}。
     */
    public static String bind(String sql, List<?> params) {
        if (params == null) return sql;
        return bind(sql, params.toArray());
    }

    /**
     * 按类型格式化单个参数值：
     * null -> NULL；String/Date/Timestamp/其他对象加单引号并转义；Boolean -> 1/0；Number 直接输出。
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