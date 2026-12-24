package com.dlz.lens.mybatis;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MyBatisStatementLocatorTest {
    @Test
    void resolvesExactClasspathXmlStatementLine() {
        MyBatisSqlInterceptor interceptor = new MyBatisSqlInterceptor();
        assertEquals(5, interceptor.findXmlStatementLine("mapper/LensTestMapper.xml", "findById"));
        assertEquals(0, interceptor.findXmlStatementLine("mapper/LensTestMapper.xml", "missing"));
    }
}
