package com.dlz.lens.client.capture;

import com.dlz.lens.protocol.model.SourceAnchorSet;
import com.dlz.lens.protocol.plugin.CaptureRecord;

/** Extension point for framework-specific source evidence. */
public interface SourceAnchorContributor {
    void contribute(CaptureRecord record, SourceAnchorSet anchors);

    default int order() { return 0; }
}
