package com.dlz.lens.mybatis;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LensMyBatisSqlLogPropertiesTest {

    @Test
    void executableSqlIsDefaultAndTemplateCanBeSelected() {
        LensMyBatisSqlLogProperties properties = new LensMyBatisSqlLogProperties();
        assertEquals("EXECUTABLE", properties.getSqlDisplayMode());

        properties.setSqlDisplayMode("template");
        assertEquals("TEMPLATE", properties.getSqlDisplayMode());

        properties.setSqlDisplayMode("unknown");
        assertEquals("EXECUTABLE", properties.getSqlDisplayMode());
    }
}
