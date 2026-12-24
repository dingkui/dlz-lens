package com.dlz.lens.admin.server;

import com.dlz.lens.admin.api.ConsoleController;
import com.dlz.lens.admin.ws.SqlWebSocketHandler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConsoleServerBoundaryTest {

    @Test
    void packagesApiWebSocketAndStaticConsoleTogether() {
        ClassLoader loader = ConsoleServerBoundaryTest.class.getClassLoader();
        assertNotNull(loader.getResource("static/console/index.html"));
        assertNotNull(ConsoleController.class);
        assertNotNull(SqlWebSocketHandler.class);
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.dlz.lens.starter.config.LensClientAutoConfiguration", false, loader));
    }
}
