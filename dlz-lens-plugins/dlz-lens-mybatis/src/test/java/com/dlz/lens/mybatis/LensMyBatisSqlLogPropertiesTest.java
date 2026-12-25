package com.dlz.lens.mybatis;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证 SQL 展示模式的默认值与归一化规则。
 */
class LensMyBatisSqlLogPropertiesTest {

    /**
     * 默认模式为 EXECUTABLE；设置 template（忽略大小写）归为 TEMPLATE；未知值回退为 EXECUTABLE。
     */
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