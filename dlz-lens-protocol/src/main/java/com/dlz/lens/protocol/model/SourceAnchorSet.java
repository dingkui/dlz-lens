package com.dlz.lens.protocol.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 源码锚点集合：按加入顺序保存某个事件的全部源码证据（{@link SourceAnchor}）。
 *
 * <p>主要能力：</p>
 * <ul>
 *   <li>按 {@link SourceAnchor#stableKey()} 去重，避免重复锚点；</li>
 *   <li>按语义角色挑选置信度最高的锚点（{@link #best(SourceAnchorRole)}）。</li>
 * </ul>
 * <p>所有公开方法均加锁（synchronized），保证采集线程与消费线程并发访问时的安全。
 * 实例通过 {@link #empty()} 创建，或直接 new；可序列化用于跨进程传输。</p>
 */
public class SourceAnchorSet implements Serializable {
    private static final long serialVersionUID = 1L;
    /** 内部锚点列表，保持加入顺序 */
    private List<SourceAnchor> anchors = new ArrayList<>();

    /**
     * 添加一个源码锚点，若其稳定键已存在则忽略（去重）。
     *
     * @param anchor 待加入的锚点；为 null 时直接忽略
     */
    public synchronized void add(SourceAnchor anchor) {
        if (anchor == null) return;
        String key = anchor.stableKey();
        for (SourceAnchor existing : anchors) {
            if (existing.stableKey().equals(key)) return;
        }
        anchors.add(anchor);
    }

    /**
     * 在指定语义角色下，选出置信度（confidence）最高的锚点。
     *
     * @param role 目标语义角色
     * @return 置信度最高的匹配锚点；没有匹配项时返回 null
     */
    public synchronized SourceAnchor best(SourceAnchorRole role) {
        SourceAnchor best = null;
        for (SourceAnchor anchor : anchors) {
            if (anchor.getRole() == role && (best == null || anchor.getConfidence() > best.getConfidence())) {
                best = anchor;
            }
        }
        return best;
    }

    /**
     * 获取锚点列表的副本（防止外部修改内部集合）。
     */
    public synchronized List<SourceAnchor> getAnchors() { return new ArrayList<>(anchors); }

    /**
     * 替换内部锚点列表；传入 null 时置为空列表。对入参做防御性拷贝。
     */
    public synchronized void setAnchors(List<SourceAnchor> anchors) {
        this.anchors = anchors == null ? new ArrayList<>() : new ArrayList<>(anchors);
    }

    /** 创建一个空的锚点集合 */
    public static SourceAnchorSet empty() { return new SourceAnchorSet(); }
}