package com.dlz.lens.mybatis;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证 XML statement 行号定位：能精确定位 classpath 资源中的 statement 行，
 * 找不到目标 id 时返回 0（表示未知而不是猜测）。
 */
class MyBatisStatementLocatorTest {
    /**
     * 在测试资源 mapper/LensTestMapper.xml 中定位 findById 在 5 行；缺失 id 返回 0。
     */
    @Test
    void resolvesExactClasspathXmlStatementLine() {
        MyBatisSqlInterceptor interceptor = new MyBatisSqlInterceptor();
        assertEquals(5, interceptor.findXmlStatementLine("mapper/LensTestMapper.xml", "findById"));
        assertEquals(0, interceptor.findXmlStatementLine("mapper/LensTestMapper.xml", "missing"));
    }
}