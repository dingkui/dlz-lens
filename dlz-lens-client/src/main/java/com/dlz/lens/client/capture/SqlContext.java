package com.dlz.lens.client.capture;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

/**
 * 线程内嵌套语义上下文：框架插件（如 MyBatis 拦截器）与 JDBC 采集之间的共享通道。
 *
 * <p>实现思路：每个线程维护一个 HashMap 栈（{@link ArrayDeque} + 栈顶 Map）。</p>
 * <ul>
 *   <li>{@link #push()} 压入新的空作用域，返回 AutoCloseable 的 {@link Scope}，关闭时弹出并恢复上层；</li>
 *   <li>{@link #set} 写入当前栈顶作用域；{@link #get} 从栈顶向栈底查找第一个包含该 key 的作用域，
 *       实现“内层覆盖外层、外层可见”的继承语义；</li>
 *   <li>{@link #remove} 只移除当前栈顶的值；{@link #clear()} 清空整个线程上下文并在栈空时移除 ThreadLocal；</li>
 *   <li>提供约定的 {@code mapperLocation} 键读写快捷方法（{@link #setMapperLocation} / {@link #getMapperLocation}）。</li>
 * </ul>
 *
 * <p>这是协议层 {@code SemanticContext} 的 Client 端具体实现，由 {@code ClientContextAccess} 委托调用。</p>
 */
public final class SqlContext {
    /** Mapper 位置约定的键名 */
    private static final String KEY_MAPPER_LOCATION = "mapperLocation";
    /** 每线程的语义作用域栈 */
    private static final ThreadLocal<Deque<Map<String, Object>>> HOLDER =
            ThreadLocal.withInitial(ArrayDeque::new);

    /** 工具类，禁止实例化 */
    private SqlContext() {}

    /**
     * 压入一个新的语义作用域。
     *
     * @return 作用域句柄，close 时自动弹出（幂等）
     */
    public static Scope push() {
        HOLDER.get().push(new HashMap<>());
        return new Scope();
    }

    /**
     * 在当前语义作用域中设置键值；值为 null 时删除该键。
     * 若栈为空则自动压入一个作用域，避免静默丢失。
     */
    public static void set(String key, Object value) {
        Deque<Map<String, Object>> stack = HOLDER.get();
        if (stack.isEmpty()) stack.push(new HashMap<>());
        if (value == null) stack.peek().remove(key); else stack.peek().put(key, value);
    }

    /**
     * 从栈顶向栈底查找并返回第一个匹配的值。
     *
     * @param key 键
     * @param <T> 值类型（由调用方保证）
     * @return 对应的值，不存在时返回 null
     */
    @SuppressWarnings("unchecked")
    public static <T> T get(String key) {
        for (Map<String, Object> frame : HOLDER.get()) {
            if (frame.containsKey(key)) return (T) frame.get(key);
        }
        return null;
    }

    /**
     * 移除并返回当前栈顶作用域中的值。
     */
    @SuppressWarnings("unchecked")
    public static <T> T remove(String key) {
        Deque<Map<String, Object>> stack = HOLDER.get();
        return stack.isEmpty() ? null : (T) stack.peek().remove(key);
    }

    /** 弹出当前作用域；栈空后移除 ThreadLocal 防止线程复用导致的内存泄漏 */
    public static void pop() {
        Deque<Map<String, Object>> stack = HOLDER.get();
        if (!stack.isEmpty()) stack.pop();
        if (stack.isEmpty()) HOLDER.remove();
    }

    /** 清空当前线程的所有语义作用域 */
    public static void clear() { HOLDER.remove(); }

    /** 设置当前 Mapper 位置（等价 set("mapperLocation", loc)） */
    public static void setMapperLocation(Object loc) { set(KEY_MAPPER_LOCATION, loc); }

    /** 读取当前 Mapper 位置（等价 get("mapperLocation")） */
    public static Object getMapperLocation() { return get(KEY_MAPPER_LOCATION); }

    /** 语义作用域句柄：close 时弹出，多次 close 只生效一次 */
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