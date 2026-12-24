package com.dlz.lens.protocol.plugin;

public final class SemanticContext {
    private SemanticContext() {}

    public static Scope push() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticPush();
        return new Scope();
    }

    public static void pop() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticPop();
    }

    public static void clear() {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticClear();
    }

    public static void set(String key, Object value) {
        if (CaptureContexts.access() != null) CaptureContexts.access().semanticSet(key, value);
    }

    @SuppressWarnings("unchecked")
    public static <T> T get(String key) {
        return CaptureContexts.access() == null
                ? null
                : (T) CaptureContexts.access().semanticGet(key);
    }

    @SuppressWarnings("unchecked")
    public static <T> T remove(String key) {
        return CaptureContexts.access() == null
                ? null
                : (T) CaptureContexts.access().semanticRemove(key);
    }

    public static void setMapperLocation(Object value) {
        set("mapperLocation", value);
    }

    public static Object getMapperLocation() {
        return get("mapperLocation");
    }

    public static final class Scope implements AutoCloseable {
        private boolean closed;

        public void close() {
            if (!closed) {
                closed = true;
                pop();
            }
        }
    }
}
