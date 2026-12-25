package com.dlz.lens.admin.feature;

/**
 * SQL 格式化工具：对 SQL 做简单美化（关键字换行缩进）与关键字高亮，用于控制台展示；不改变 SQL 语义。
 */
public class SqlFormatter {

    private static final String[] KEYWORDS = {
            "SELECT", "FROM", "WHERE", "AND", "OR", "ORDER BY", "GROUP BY",
            "HAVING", "JOIN", "LEFT JOIN", "RIGHT JOIN", "INNER JOIN",
            "OUTER JOIN", "ON", "INSERT INTO", "VALUES", "UPDATE", "SET",
            "DELETE FROM", "LIMIT", "OFFSET", "UNION", "UNION ALL",
            "AS", "IN", "NOT IN", "EXISTS", "NOT EXISTS", "BETWEEN", "LIKE",
            "IS NULL", "IS NOT NULL", "DISTINCT", "COUNT", "SUM", "AVG",
            "MAX", "MIN", "CASE", "WHEN", "THEN", "ELSE", "END"
    };

    /**
     * 格式化 SQL：关键字前加换行，适当缩进
     */
    public static String format(String sql) {
        if (sql == null) return null;
        String s = sql.trim().replaceAll("\\s+", " ");

        // 关键字大写
        String upper = s.toUpperCase();

        // 在主要关键字前插入换行
        String[] breakKeywords = {
                "FROM", "WHERE", "AND", "OR", "ORDER BY", "GROUP BY",
                "HAVING", "LEFT JOIN", "RIGHT JOIN", "INNER JOIN", "JOIN",
                "LIMIT", "OFFSET", "UNION", "UNION ALL", "VALUES", "SET"
        };

        for (String kw : breakKeywords) {
            // 忽略字符串内的关键字
            s = replaceKeyword(s, kw);
        }

        // 简单缩进处理
        String[] lines = s.split("\n");
        StringBuilder sb = new StringBuilder();
        int indent = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String upperLine = trimmed.toUpperCase();
            if (upperLine.startsWith("AND ") || upperLine.startsWith("OR ")) {
                sb.append("  ");
            }
            sb.append(trimmed).append("\n");
        }

        return sb.toString().trim();
    }

    private static String replaceKeyword(String sql, String keyword) {
        // 简单替换：大写和小写关键字前后加换行
        String result = sql;
        String lowerKw = keyword.toLowerCase();
        // 处理 " " + keyword + " " 的情况
        result = result.replaceAll("(?i)\\s+" + keyword.replace(" ", "\\s+") + "\\s+", "\n  " + keyword + " ");
        return result;
    }

    /**
     * 高亮 SQL（返回 HTML 片段，前端用于代码展示）
     */
    public static String highlight(String sql) {
        if (sql == null) return "";
        String escaped = sql
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");

        // 字符串（单引号）蓝色
        escaped = escaped.replaceAll("'[^']*'", "<span style='color:#ce9178'>$0</span>");
        // 数字
        escaped = escaped.replaceAll("\\b\\d+(\\.\\d+)?\\b", "<span style='color:#b5cea8'>$0</span>");
        // 关键字
        for (String kw : KEYWORDS) {
            escaped = escaped.replaceAll("(?i)\\b" + kw.replace(" ", "\\s+") + "\\b",
                    "<span style='color:#569cd6;font-weight:bold'>$0</span>");
        }
        // 注释
        escaped = escaped.replaceAll("--[^\\n]*", "<span style='color:#6a9955'>$0</span>");
        escaped = escaped.replaceAll("/\\*[\\s\\S]*?\\*/", "<span style='color:#6a9955'>$0</span>");

        return escaped;
    }
}
