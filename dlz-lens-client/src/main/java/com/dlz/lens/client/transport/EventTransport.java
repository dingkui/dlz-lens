package com.dlz.lens.client.transport;
import com.dlz.lens.protocol.transport.TraceCompletion;

import com.dlz.lens.protocol.model.EventRecord;

/** Client-side delivery boundary. Implementations must never block a business thread. */
public interface EventTransport extends AutoCloseable {
    default boolean canCollect() { return true; }
    void publish(EventRecord record);
    void complete(TraceCompletion completion);
    default long getDroppedCount() { return 0; }
    default int getQueueSize() { return 0; }
    default java.util.Map<String, Object> getDiagnostics() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("queueSize", getQueueSize()); result.put("droppedCount", getDroppedCount());
        result.put("state", "UNKNOWN"); return result;
    }
    @Override default void close() { }
}
