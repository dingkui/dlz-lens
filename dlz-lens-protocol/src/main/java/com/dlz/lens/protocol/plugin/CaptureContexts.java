package com.dlz.lens.protocol.plugin;
/** Runtime service registration, with no thread-local or framework implementation. */
public final class CaptureContexts {
    private static volatile ContextAccess access;

    private CaptureContexts() {}

    public static void install(ContextAccess value) {
        access = value;
    }

    public static TraceContext current() {
        return access == null ? null : access.current();
    }

    public static ContextSnapshot capture() {
        return access == null ? null : access.capture();
    }

    public static ContextScope activate(ContextSnapshot value) {
        return access == null || value == null ? ContextScope.NOOP : access.activate(value);
    }

    public static void replay(ContextSnapshot value) {
        if (access != null && value != null) access.replay(value);
    }

    public static boolean isSuppressed() {
        return access != null && access.suppressed();
    }

    public static String currentTraceId() {
        return access == null ? null : access.logTraceId();
    }

    public static String resolveSource(String type, String file) {
        return access == null ? null : access.resolveSource(type, file);
    }

    static ContextAccess access() {
        return access;
    }
}
