package com.dlz.lens.admin.analysis;
/**
 * 观测标签校验工具：scenario/inputLabel/environment 等标签为空时归一为空串，非空时必须是 1~64 位字母数字或 {@code _ . : -} 标识符，否则抛 IllegalArgumentException。
 */
final class ObservationLabels {
    static String validate(String value) {
        if(value==null || value.trim().isEmpty())return "";
        if(!value.trim().matches("[A-Za-z0-9_.:-]{1,64}"))throw new IllegalArgumentException("Invalid observation label");return value.trim();
    }
}
