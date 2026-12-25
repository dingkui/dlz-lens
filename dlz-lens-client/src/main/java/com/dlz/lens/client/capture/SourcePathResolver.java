package com.dlz.lens.client.capture;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 源码路径解析器：定位并校验本地源码文件，为 IDE 跳转提供绝对路径。
 *
 * <p>实现要点：</p>
 * <ul>
 *   <li>解析结果按「ClassLoader 实例 + 类名 + 文件名」缓存；未命中也会缓存（空串占位），
 *       缓存超过 10000 条时整体清空以限制内存；</li>
 *   <li>通过 {@link #setSourceRoots(Collection)} 配置源码根目录（可以是源码目录、项目目录或模块目录），
 *       修改后清空缓存使之前的未命中可被重新解析；</li>
 *   <li>解析顺序：映射的源码根（根目录下直接拼接或探测 src/main/java 等常见布局）→
 *       根据 ClassLoader 的 .class 资源定位输出目录（classes/test-classes），再向上最多 8 层查找
 *       src/main/java、src/main/kotlin 或 src/test 对应目录，优先匹配测试/主源码集；</li>
 *   <li>对类名/文件名做严格校验，拒绝包含路径分隔符、{@code ..} 或冒号的输入，防止路径穿越；</li>
 *   <li>只返回真实存在的文件（canonical 路径），无法验证时返回 null。</li>
 * </ul>
 */
public final class SourcePathResolver {
    /** 解析结果缓存（空串表示已确认不存在） */
    private static final ConcurrentHashMap<String, String> CACHE = new ConcurrentHashMap<>();
    /** 显式配置的源码根目录列表（volatile 允许动态更新） */
    private static volatile List<File> sourceRoots = Collections.emptyList();
    /** 工具类，禁止实例化 */
    private SourcePathResolver() { }

    /**
     * 设置源码根目录映射。根可以是源码目录，也可以是项目/模块目录。
     * 更新映射会清空缓存（包括未命中的缓存）。
     *
     * @param roots 源码根路径列表，可为 null
     */
    public static void setSourceRoots(Collection<String> roots) {
        List<File> mapped = new ArrayList<>();
        if (roots != null) for (String root : roots) {
            if (root != null && !root.trim().isEmpty()) mapped.add(new File(root.trim()).getAbsoluteFile());
        }
        sourceRoots = Collections.unmodifiableList(mapped);
        CACHE.clear();
    }

    /**
     * 解析指定类的源码绝对路径。
     *
     * @param className 全限定类名（内部类名或带 $ 的形式会被归一化为外层类）
     * @param fileName  源文件名，为空时按类简单名推导为 {@code SimpleName.java}
     * @return 验证存在的源码绝对路径；无法解析时返回 null
     */
    public static String resolve(String className, String fileName) {
        if (className == null || className.isEmpty() || className.contains("/")
                || className.contains("\\") || className.contains("..") || className.contains(":")) return null;
        String outerClass = className.split("\\$", 2)[0];
        String name = fileName == null || fileName.isEmpty()
                ? outerClass.substring(outerClass.lastIndexOf('.') + 1) + ".java" : fileName;
        if (name.contains("/") || name.contains("\\") || name.contains(":") || name.equals("..")) return null;
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = SourcePathResolver.class.getClassLoader();
        String key = System.identityHashCode(loader) + "#" + className + "#" + name;
        String cached = CACHE.get(key);
        if (cached != null) return cached.isEmpty() ? null : cached;
        int lastDot = outerClass.lastIndexOf('.');
        String relative = (lastDot < 0 ? "" : outerClass.substring(0, lastDot).replace('.', '/') + "/") + name;
        String result = findMapped(relative);
        if (result == null && !className.startsWith("java.")) {
            String resource = className.replace('.', '/') + ".class";
            URL url = loader.getResource(resource);
            if (url == null) {
                resource = outerClass.replace('.', '/') + ".class";
                url = loader.getResource(resource);
            }
            if (url != null && "file".equalsIgnoreCase(url.getProtocol())) {
                try {
                    File classFile = new File(url.toURI());
                    File output = classFile;
                    for (String ignored : resource.split("/")) output = output == null ? null : output.getParentFile();
                    result = findFromOutput(output, relative);
                } catch (Exception ignored) { }
            }
        }
        if (CACHE.size() > 10000) CACHE.clear();
        CACHE.put(key, result == null ? "" : result);
        return result;
    }

    /** 在显式配置的源码根中查找文件 */
    private static String findMapped(String relative) {
        for (File root : sourceRoots) {
            String found = findUnder(root, relative);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * 根据类输出目录反推源码目录：判断是 test 还是 main 源码集，向上最多 8 层探测
     * src/{main|test}/{java|kotlin}/relative，最后回退为输出目录下的相对路径（资源文件）。
     */
    private static String findFromOutput(File output, String relative) {
        if (output == null) return null;
        // Maven and Gradle keep test and main sources separate; prefer the matching source set.
        String path = output.getPath().replace('\\', '/');
        boolean test = path.endsWith("/test-classes") || path.endsWith("/test");
        File probe = output;
        for (int i = 0; i < 8 && probe != null; i++, probe = probe.getParentFile()) {
            String sourceSet = test ? "test" : "main";
            String found = existing(new File(probe, "src/" + sourceSet + "/java/" + relative));
            if (found == null) found = existing(new File(probe, "src/" + sourceSet + "/kotlin/" + relative));
            if (found != null) return found;
        }
        return existing(new File(output, relative));
    }

    /** 在给定根目录下尝试直接路径及常见源码目录布局（src/main/java、src/main/kotlin、src/test/*、src） */
    private static String findUnder(File root, String relative) {
        String found = existing(new File(root, relative));
        if (found != null) return found;
        String[] directories = {"src/main/java", "src/main/kotlin", "src/test/java", "src/test/kotlin", "src"};
        for (String directory : directories) {
            found = existing(new File(root, directory + "/" + relative));
            if (found != null) return found;
        }
        return null;
    }

    /** 文件存在则返回规范绝对路径，否则返回 null */
    private static String existing(File file) {
        if (!file.isFile()) return null;
        try { return file.getCanonicalPath(); } catch (Exception ignored) { return file.getAbsolutePath(); }
    }
}