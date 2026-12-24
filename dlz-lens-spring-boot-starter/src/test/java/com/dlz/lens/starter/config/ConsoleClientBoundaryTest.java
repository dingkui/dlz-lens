package com.dlz.lens.starter.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
