package com.dlz.lens.starter.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 客户端边界测试：验证 Starter 不打包浏览器服务端类或静态控制台资源。
 */
class ConsoleClientBoundaryTest {

    @Test
    void doesNotPackageBrowserServerClassesOrStaticConsole() {
        ClassLoader loader = ConsoleClientBoundaryTest.class.getClassLoader();
        assertNull(loader.getResource("static/console/index.html"));
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.dlz.lens.admin.ws.SqlWebSocketHandler", false, loader));
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.dlz.lens.admin.api.ConsoleController", false, loader));
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.dlz.lens.admin.persistence.EvidenceDatabase", false, loader));
    }
}
