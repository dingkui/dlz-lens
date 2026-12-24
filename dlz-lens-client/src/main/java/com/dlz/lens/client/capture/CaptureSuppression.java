package com.dlz.lens.client.capture;

import java.util.concurrent.Callable;

/** Prevents DLZ-Lens infrastructure IO from appearing in user stories. */
public final class CaptureSuppression {
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();
    private CaptureSuppression() {}
    public static boolean isSuppressed() {
        Integer depth = DEPTH.get();
        return depth != null && depth > 0;
    }
    public static <T> T call(Callable<T> action) throws Exception {
        Integer previous = DEPTH.get();
        DEPTH.set(previous == null ? 1 : previous + 1);
        try { return action.call(); }
        finally { if (previous == null) DEPTH.remove(); else DEPTH.set(previous); }
    }
    public static void run(CheckedRunnable action) throws Exception {
        call(() -> { action.run(); return null; });
    }
    public interface CheckedRunnable { void run() throws Exception; }
}
