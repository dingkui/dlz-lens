package com.dlz.lens.protocol.transport;

import com.dlz.lens.protocol.model.EventRecord;
import java.util.Collections;
import java.util.regex.Pattern;

/** Conservative SQL template shared by the producer and the receiver when parameter pushing is off. */
public final class ParameterPolicy {
    private ParameterPolicy() {}
    private static final Pattern VALUE=Pattern.compile("(?s)'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|/\\*.*?\\*/|--[^\\r\\n]*|(?i)(?<![\\w.])(?:0x[0-9a-f]+|\\d+(?:\\.\\d+)?(?:e[-+]?\\d+)?)(?![\\w.])");
    public static void strip(EventRecord event) {
        event.setParameters(Collections.emptyList());
        event.setParams(null);
        event.setBoundSql(null);
        if(event.getType()==null || !event.getType().isSql()) return;
        String sql=event.getSql();
        if(sql==null) return;
        event.setSql(template(sql));
    }
    public static String template(String sql) {
        String safe=VALUE.matcher(sql).replaceAll("?");
        if(safe.contains("'") || safe.contains("\"") || safe.contains("/*") || safe.contains("$") || sql.contains("\\"))
            safe="[masked]";
        return safe;
    }
}
