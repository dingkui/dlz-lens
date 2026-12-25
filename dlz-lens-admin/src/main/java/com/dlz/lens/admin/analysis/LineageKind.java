package com.dlz.lens.admin.analysis;

/**
 * 跨两个构建的 Story Type 谱系关系枚举：SAME（相同）、IMPLEMENTATION_MOVED（实现位置变化）、EVOLVED（演化）、SPLIT（拆分）、MERGED（合并）、ADDED（新增）、UNOBSERVED（未观测）、REMOVED_BY_CASE（因案例移除）。由 StoryDiffService 基于证据判定。
 */
public enum LineageKind {
    SAME,
    IMPLEMENTATION_MOVED,
    EVOLVED,
    SPLIT,
    MERGED,
    ADDED,
    UNOBSERVED,
    REMOVED_BY_CASE
}
