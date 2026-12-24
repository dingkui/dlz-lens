package com.dlz.lens.admin.analysis;

/** Evidence-aware relationship between story types across two builds. */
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
