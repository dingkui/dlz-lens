package com.dlz.lens.client.capture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.net.URLClassLoader;
import java.util.Collections;
import com.dlz.lens.protocol.model.CallerInfo;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SourcePathResolver 单元测试
 * <p>通过测试类自身的 class 定位 code source 目录，验证能推导出 src/main/java 或 src/test/java 下的源码路径。</p>
 */
class SourcePathResolverTest {

    @Test
    void resolveReturnsAbsolutePathForClassOnClasspath() {
        // 用测试类自身（在 target/test-classes 下）验证解析逻辑
        String path = SourcePathResolver.resolve(
                "com.dlz.lens.client.capture.SourcePathResolver",
                "SourcePathResolver.java");
        // 期望能定位到 src/main/java 下的源文件
        assertNotNull(path, "应能解析出源码绝对路径");
        assertTrue(new File(path).isFile(), "解析出的路径应指向真实存在的文件: " + path);
        assertTrue(path.endsWith("SourcePathResolver.java"), "路径应以源文件名结尾: " + path);
    }

    @Test
    void resolveReturnsNullForUnknownClass() {
        // 不存在的类应返回 null，不抛异常
        assertNull(SourcePathResolver.resolve("com.dlz.lens.nonexistent.NoSuchClass", "NoSuchClass.java"));
    }

    @Test
    void resolveHandlesNullAndEmpty() {
        assertNull(SourcePathResolver.resolve(null, null));
        assertNull(SourcePathResolver.resolve("", ""));
    }

    @Test
    void explicitModuleMappingSupportsPackagedClassesAndInvalidatesMiss(@TempDir Path directory) throws Exception {
        assertNull(SourcePathResolver.resolve("example.Outer$Nested", null));
        Path source = directory.resolve("src/main/java/example/Outer.java");
        Files.createDirectories(source.getParent());
        Files.write(source, "class Outer {}".getBytes(StandardCharsets.UTF_8));
        SourcePathResolver.setSourceRoots(Collections.singletonList(directory.toString()));
        try {
            assertEquals(source.toFile().getCanonicalPath(), SourcePathResolver.resolve("example.Outer$Nested", null));
            assertNull(SourcePathResolver.resolve("example.Outer", "../../private.txt"));
        } finally { SourcePathResolver.setSourceRoots(Collections.emptyList()); }
    }

    @Test
    void gradleClassesResolveAgainstCorrectSourceSet(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("build/classes/java/test");
        Path classFile = output.resolve("example/TestService.class");
        Path source = directory.resolve("src/test/java/example/TestService.java");
        Files.createDirectories(classFile.getParent());
        Files.createDirectories(source.getParent());
        Files.write(classFile, new byte[0]);
        Files.write(source, "class TestService {}".getBytes(StandardCharsets.UTF_8));
        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{output.toUri().toURL()}, null)) {
            Thread.currentThread().setContextClassLoader(loader);
            assertEquals(source.toFile().getCanonicalPath(), SourcePathResolver.resolve("example.TestService", null));
        } finally { Thread.currentThread().setContextClassLoader(original); }
    }

}
