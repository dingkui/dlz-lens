package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.SqlParameter;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 控制台专用 SQL 导出记录：根据模板与已采集参数重建单条可展示 SQL，但绝不执行 SQL、绝不插值未知或已掩码值。
 *
 * <p>安全规则：遇到 [masked]、截断、二进制、NUL、敏感字段名（password/token 等）、数据库方言转义或占位符不匹配时返回 unavailable 原因，而不是猜测结果。</p>
 */
public record CaseSql(String sql, String unavailable) {
    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?");
    private static final Pattern SENSITIVE = Pattern.compile("(?i)\\b(password|passwd|pwd|secret|token|authorization|cookie|session_id|api_key|access_key)\\b");

    public static CaseSql capture(SqlRecord record) {
        if (record.getType()==null || !record.getType().isSql()) return null;
        String template=record.getSql();
        if (missing(template) || template.isBlank()) return unavailable("SQL 已脱敏或截断");
        if (SENSITIVE.matcher(template).find()) return unavailable("涉及敏感字段");
        List<SqlParameter> args=record.getParameters()==null ? List.of() : record.getParameters();
        StringBuilder out=new StringBuilder();
        int index=0;
        char quote=0;
        for (int i=0;i<template.length();i++) {
            char c=template.charAt(i);
            char next=i+1<template.length()?template.charAt(i+1):0;
            if (quote!=0) {
                out.append(c);
                if (c=='\\') return unavailable("字符串转义依赖数据库方言");
                if (c==quote) {
                    if (next==quote) out.append(template.charAt(++i));
                    else quote=0;
                }
            } else if (c=='\'' || c=='"' || c=='\u0060') {
                quote=c;
                out.append(c);
            } else if (c=='-' && next=='-') {
                int end=template.indexOf('\n',i);
                if (end<0) end=template.length();
                out.append(template,i,end);
                i=end-1;
            } else if (c=='/' && next=='*') {
                int end=template.indexOf("*/",i+2);
                if (end<0) return unavailable("注释不完整");
                out.append(template,i,end+2);
                i=end+1;
            } else if (c=='$' && (next=='$'||Character.isJavaIdentifierPart(next))) {
                return unavailable("不支持该 SQL 方言的占位或引用方式");
            } else if (c=='?') {
                if (index>=args.size()) return unavailable("缺少绑定参数或 SQL 常量已脱敏");
                String value=literal(args.get(index++));
                if (value==null) return unavailable("参数 "+index+" 已脱敏、截断或类型不支持");
                out.append(value);
            } else out.append(c);
        }
        if (quote!=0 || index!=args.size()) return unavailable("SQL 与参数数量不匹配");
        return new CaseSql(out.toString(),null);
    }

    private static boolean missing(String value) {
        return value==null || value.contains("[masked]") || value.startsWith("[binary:") ||
                value.endsWith("...") || value.indexOf('\0')>=0;
    }
    private static CaseSql unavailable(String message) { return new CaseSql(null,message); }

    private static String literal(SqlParameter param) {
        if (param==null || param.getType()==null) return null;
        String v=param.getValue();
        if (v==null && "null".equals(param.getType())) return "NULL";
        if (missing(v)) return null;
        return switch (param.getType()) {
            case "Integer","Long","Short","Byte","Double","Float","BigInteger","BigDecimal" ->
                    NUMBER.matcher(v).matches()?v:null;
            case "Boolean" -> "true".equals(v)?"TRUE":"false".equals(v)?"FALSE":null;
            case "String","Character","UUID","Timestamp","Time","LocalTime","LocalDate","LocalDateTime" ->
                    v.contains("\\")?null:"'"+v.replace("'","''")+"'";
            case "Date" -> v.matches("\\d{4}-\\d{2}-\\d{2}")?"'"+v+"'":null;
            default -> null;
        };
    }
}
