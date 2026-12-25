package com.dlz.lens.protocol.plugin;

import lombok.Getter;

import java.util.*;

/**
 * 插件描述符：描述一个采集插件的唯一标识以及它能产生的事件类型集合。
 *
 * <p>插件 ID 有固定命名规范：以小写字母开头，仅包含小写字母、数字、点、连字符，
 * 长度 1~64（正则 {@code [a-z][a-z0-9.-]{0,63}}），不符合时构造即抛出
 * {@link IllegalArgumentException}。事件类型集合会做防御性拷贝并不可变。</p>
 */
@Getter
public final class PluginDescriptor {
    /** 插件唯一 ID（如 "mybatis"、"feign"） */
    private final String id;
    /** 该插件声明能产生的事件类型集合（不可变、去重且保持传入顺序） */
    private final Set<String> eventTypes;

    /**
     * 构造插件描述符。
     *
     * @param id         插件 ID，必须符合命名规范
     * @param eventTypes 事件类型列表（可为空）
     * @throws IllegalArgumentException ID 不符合规范时抛出
     */
    public PluginDescriptor(String id, String... eventTypes) {
        if (id == null || !id.matches("[a-z][a-z0-9.-]{0,63}"))
            throw new IllegalArgumentException("Invalid plugin id");
        this.id = id;
        this.eventTypes =
                Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(eventTypes)));
    }

    /** 获取插件名称（当前与 id 相同，提供语义化别名） */
    public String getName() {
        return id;
    }

}