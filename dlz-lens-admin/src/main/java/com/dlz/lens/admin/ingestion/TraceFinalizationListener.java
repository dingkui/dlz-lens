package com.dlz.lens.admin.ingestion;

import com.dlz.lens.admin.model.RequestTrace;

/**
 * Runs on the collector consumer after queued and tracked asynchronous evidence reaches its cutoff.
 */
public interface TraceFinalizationListener {
    void onFinalized(RequestTrace trace);
}
