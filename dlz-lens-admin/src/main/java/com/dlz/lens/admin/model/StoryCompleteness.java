package com.dlz.lens.admin.model;

/**
 * 故事完整性状态枚举：OPEN（进行中）、COMPLETE（完整）、PARTIAL（存在已知丢弃/截断）、TIMED_OUT（等待异步或超时未完整）。仅 COMPLETE 可用于可靠基线。
 */
public enum StoryCompleteness {
    OPEN,
    COMPLETE,
    PARTIAL,
    TIMED_OUT
}
