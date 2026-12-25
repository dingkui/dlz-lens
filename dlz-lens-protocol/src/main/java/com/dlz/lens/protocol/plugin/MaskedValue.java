package com.dlz.lens.protocol.plugin;

import lombok.Getter;

/**
 * 仅保留类型的参数占位标记：当采集器有意不保留参数值时使用。
 *
 * <p>用法：在需要采集参数结构但禁止落盘真实值时，用 {@link #ofType(String)} 或
 * {@link #of(Object)} 生成占位对象替代真实参数值，既保留“类型信息”，又不泄露敏感数据。</p>
 */
@Getter
public final class MaskedValue {
    /** 被掩码参数的原始类型名（无法确定时为 "unknown"/"null"） */
    private final String type;

    /** 私有构造，强制通过静态工厂方法创建 */
    private MaskedValue(String type) {
        this.type = type;
    }

    /**
     * 按明确给定的类型名创建掩码值。
     *
     * @param type 类型名；为 null 时使用 "unknown"
     * @return 掩码值占位对象
     */
    public static MaskedValue ofType(String type) {
        return new MaskedValue(type == null ? "unknown" : type);
    }

    /**
     * 根据真实值推断其类型名并创建掩码值（不保留真实值本身）。
     *
     * @param value 原始值；为 null 时类型记为 "null"
     * @return 掩码值占位对象
     */
    public static MaskedValue of(Object value) {
        return new MaskedValue(value == null ? "null" : value.getClass().getSimpleName());
    }

}