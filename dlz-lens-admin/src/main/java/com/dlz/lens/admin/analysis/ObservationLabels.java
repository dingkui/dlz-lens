package com.dlz.lens.admin.analysis;
final class ObservationLabels {
    static String validate(String value) {
        if(value==null || value.trim().isEmpty())return "";
        if(!value.trim().matches("[A-Za-z0-9_.:-]{1,64}"))throw new IllegalArgumentException("Invalid observation label");return value.trim();
    }
}
