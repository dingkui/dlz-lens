package com.dlz.lens.client.capture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/** Nested per-thread semantic context shared by framework plugins and JDBC capture. */
public final class SqlContext {
    private static final String KEY_MAPPER_LOCATION = "mapperLocation";
    private static final ThreadLocal<Deque<Map<String, Object>>> HOLDER =
            ThreadLocal.withInitial(ArrayDeque::new);

    private SqlContext() {}

    public static Scope push() {
        HOLDER.get().push(new HashMap<>());
        return new Scope();
    }

    public static void set(String key, Object value) {
        Deque<Map<String, Object>> stack = HOLDER.get();
        if (stack.isEmpty()) stack.push(new HashMap<>());
        if (value == null) stack.peek().remove(key); else stack.peek().put(key, value);
    }

    @SuppressWarnings("unchecked")
    public static <T> T get(String key) {
        for (Map<String, Object> frame : HOLDER.get()) {
            if (frame.containsKey(key)) return (T) frame.get(key);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static <T> T remove(String key) {
        Deque<Map<String, Object>> stack = HOLDER.get();
        return stack.isEmpty() ? null : (T) stack.peek().remove(key);
    }

    public static void pop() {
        Deque<Map<String, Object>> stack = HOLDER.get();
        if (!stack.isEmpty()) stack.pop();
        if (stack.isEmpty()) HOLDER.remove();
    }

    public static void clear() { HOLDER.remove(); }
    public static void setMapperLocation(Object loc) { set(KEY_MAPPER_LOCATION, loc); }
    public static Object getMapperLocation() { return get(KEY_MAPPER_LOCATION); }

    public static final class Scope implements AutoCloseable {
        private boolean closed;
        @Override public void close() {
            if (!closed) {
                closed = true;
                SqlContext.pop();
            }
        }
    }
}
