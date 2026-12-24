package com.dlz.lens.mybatis;

import lombok.Getter;
import lombok.Setter;

/** Configuration for the optional standalone MyBatis SQL logger. */
@Getter
public class LensMyBatisSqlLogProperties {
    @Setter private boolean enabled = true;
    @Setter private boolean showCaller = true;
    @Setter private boolean showMapper = true;
    /** TEMPLATE keeps '?' plus a params suffix; EXECUTABLE inlines safely formatted values. */
    private String sqlDisplayMode = "EXECUTABLE";
    @Setter private String loggerName = "dlz-sql";

    public void setSqlDisplayMode(String sqlDisplayMode) {
        this.sqlDisplayMode = "TEMPLATE".equalsIgnoreCase(sqlDisplayMode) ? "TEMPLATE" : "EXECUTABLE";
    }
}
