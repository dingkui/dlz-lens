package com.dlz.lens.protocol.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Ordered source evidence for an event. */
public class SourceAnchorSet implements Serializable {
    private static final long serialVersionUID = 1L;
    private List<SourceAnchor> anchors = new ArrayList<>();

    public synchronized void add(SourceAnchor anchor) {
        if (anchor == null) return;
        String key = anchor.stableKey();
        for (SourceAnchor existing : anchors) {
            if (existing.stableKey().equals(key)) return;
        }
        anchors.add(anchor);
    }

    public synchronized SourceAnchor best(SourceAnchorRole role) {
        SourceAnchor best = null;
        for (SourceAnchor anchor : anchors) {
            if (anchor.getRole() == role && (best == null || anchor.getConfidence() > best.getConfidence())) {
                best = anchor;
            }
        }
        return best;
    }

    public synchronized List<SourceAnchor> getAnchors() { return new ArrayList<>(anchors); }
    public synchronized void setAnchors(List<SourceAnchor> anchors) {
        this.anchors = anchors == null ? new ArrayList<>() : new ArrayList<>(anchors);
    }

    public static SourceAnchorSet empty() { return new SourceAnchorSet(); }
}
