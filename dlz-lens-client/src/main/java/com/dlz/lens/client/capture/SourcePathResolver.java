package com.dlz.lens.client.capture;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Resolves verified local source files, including explicitly mapped sources for packaged applications. */
public final class SourcePathResolver {
    private static final ConcurrentHashMap<String, String> CACHE = new ConcurrentHashMap<>();
    private static volatile List<File> sourceRoots = Collections.emptyList();
    private SourcePathResolver() { }

    /** Roots may be source directories or project/module directories. Updating mappings invalidates misses. */
    public static void setSourceRoots(Collection<String> roots) {
        List<File> mapped = new ArrayList<>();
        if (roots != null) for (String root : roots) {
            if (root != null && !root.trim().isEmpty()) mapped.add(new File(root.trim()).getAbsoluteFile());
        }
        sourceRoots = Collections.unmodifiableList(mapped);
        CACHE.clear();
    }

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

    private static String findMapped(String relative) {
        for (File root : sourceRoots) {
            String found = findUnder(root, relative);
            if (found != null) return found;
        }
        return null;
    }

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

    private static String existing(File file) {
        if (!file.isFile()) return null;
        try { return file.getCanonicalPath(); } catch (Exception ignored) { return file.getAbsolutePath(); }
    }
}
