package com.dlz.lens.admin.feature;

import java.util.Locale;

/**
 * SQL 归一化（sqlDigest）工具：将 SQL 中的字符串、数字、IN 列表等具体值替换为占位符，保留结构，使同模式不同参数的 SQL 聚合为同一模式。
 *
 * <p>提供三类归一化：展示/热点统计用 normalize、指纹比对用 normalizeForFingerprint、故事身份用 normalizeForStoryIdentity（可去除高基数查询变体），以及查询变体签名。附带 SELECT 判断与顶层子句移除等辅助。</p>
 */
public final class SqlDigest {

    private SqlDigest() {}

    /**
     * 归一化 SQL 为聚合模式。
     * <ul>
     *   <li>去除注释（-- 与 /* *\/）</li>
     *   <li>小写化、压缩空白</li>
     *   <li>字符串字面量、数字、IN 列表、参数占位符统一替换为 {@code ?}</li>
     * </ul>
     */
    public static String normalize(String sql) {
        String canonical = normalizeForFingerprint(sql);
        return canonical.length() > 300 ? canonical.substring(0, 300) : canonical;
    }

    /**
     * Canonical SQL used by Story identity. Unlike the presentation digest this value is never
     * truncated: structure after an arbitrary display limit must still affect the fingerprint.
     */
    public static String normalizeForFingerprint(String sql) {
        if (sql == null || sql.isEmpty()) return "";
        String s = sql;

        // 去注释（行注释 -- 与块注释）
        s = s.replaceAll("(?s)/\\*.*?\\*/", " ");
        s = s.replaceAll("(?m)--.*$", " ");

        // 字符串字面量 -> ?
        s = s.replaceAll("'(?:''|[^'])*'", "?");

        // 数字（含正负号和小数）-> ?。边界排除标识符与版本号中的数字。
        s = s.replaceAll("(?<![\\w.])[-+]?\\d+(?:\\.\\d+)?(?![\\w.])", "?");

        // IN (...) 列表 -> IN (?)
        s = s.replaceAll("(?i)\\bIN\\s*\\(\\s*\\?\\s*(?:\\s*,\\s*\\?\\s*)*\\)", "IN (?)");

        // 参数占位符（? 与 :name 与 #{...}）统一为 ?
        s = s.replaceAll("\\?\\s*,\\s*\\?", "?");
        s = s.replaceAll(":\\w+", "?");
        s = s.replaceAll("#\\{[^}]*}", "?");

        // 压缩空白并小写
        s = s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);

        return s;
    }

    /**
     * SQL material used by Story identity. SELECT filter combinations, sorting and pagination
     * are query variants under one behavior type; table, projection, joins, grouping and set
     * operations remain identity-bearing. Mutating statements keep their exact normalized shape.
     */
    public static String normalizeForStoryIdentity(String sql, String operationType) {
        String exact = normalizeForFingerprint(sql);
        if (exact.isEmpty() || !isSelect(exact, operationType)) return exact;

        String semantic = removeAllTopLevelClauses(exact, "where",
                "group by", "having", "union", "intersect", "except", "order by",
                "limit", "offset", "fetch", "for update", "for share");
        semantic = removeAllTopLevelClauses(semantic, "having",
                "union", "intersect", "except", "order by", "limit", "offset", "fetch",
                "for update", "for share");
        semantic = removeAllTopLevelClauses(semantic, "order by",
                "limit", "offset", "fetch", "for update", "for share", "union", "intersect", "except");
        semantic = removeAllTopLevelClauses(semantic, "limit",
                "offset", "fetch", "for update", "for share", "union", "intersect", "except");
        semantic = removeAllTopLevelClauses(semantic, "offset",
                "fetch", "for update", "for share", "union", "intersect", "except");
        semantic = removeAllTopLevelClauses(semantic, "fetch",
                "for update", "for share", "union", "intersect", "except");
        return semantic.trim().replaceAll("\\s+", " ");
    }

    /** Exact value-free query shape retained below StoryType for diagnostics and Case analysis. */
    public static String queryVariantSignature(String sql) {
        return normalizeForFingerprint(sql);
    }

    private static boolean isSelect(String exact, String operationType) {
        if (operationType != null && "SELECT".equalsIgnoreCase(operationType)) return true;
        return exact.startsWith("select ") || exact.startsWith("with ");
    }

    private static String removeAllTopLevelClauses(String input, String clause, String... boundaries) {
        String result = input;
        int searchFrom = 0;
        while (true) {
            int start = findTopLevelKeyword(result, clause, searchFrom);
            if (start < 0) return result;
            int end = result.length();
            for (String boundary : boundaries) {
                int candidate = findTopLevelKeyword(result, boundary, start + clause.length());
                if (candidate >= 0 && candidate < end) end = candidate;
            }
            String before = result.substring(0, start).trim();
            String after = end >= result.length() ? "" : result.substring(end).trim();
            result = before + (before.isEmpty() || after.isEmpty() ? "" : " ") + after;
            searchFrom = Math.max(0, before.length());
        }
    }

    /** Finds a keyword outside parentheses and quoted identifiers. Input is already whitespace-normalized. */
    private static int findTopLevelKeyword(String value, String keyword, int fromIndex) {
        int depth = 0;
        boolean doubleQuoted = false;
        boolean backtickQuoted = false;
        for (int i = 0; i <= value.length() - keyword.length(); i++) {
            char current = value.charAt(i);
            if (current == '"' && !backtickQuoted) doubleQuoted = !doubleQuoted;
            else if (current == '`' && !doubleQuoted) backtickQuoted = !backtickQuoted;
            if (doubleQuoted || backtickQuoted) continue;
            if (current == '(') { depth++; continue; }
            if (current == ')') { depth = Math.max(0, depth - 1); continue; }
            if (i < fromIndex || depth != 0 || !value.regionMatches(true, i, keyword, 0, keyword.length())) continue;
            int left = i - 1;
            int right = i + keyword.length();
            if ((left < 0 || !isIdentifierCharacter(value.charAt(left)))
                    && (right >= value.length() || !isIdentifierCharacter(value.charAt(right)))) return i;
        }
        return -1;
    }

    private static boolean isIdentifierCharacter(char value) {
        return Character.isLetterOrDigit(value) || value == '_' || value == '$';
    }
}
