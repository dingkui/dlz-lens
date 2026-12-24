package com.dlz.lens.client.context;

import com.dlz.lens.client.capture.*;
import com.dlz.lens.protocol.plugin.*;

public final class ClientContextAccess implements ContextAccess {
    public TraceContext current() {
        return RuntimeTraceContext.get();
    }

    public ContextSnapshot capture() {
        return RuntimeTraceContext.capture();
    }

    public void replay(ContextSnapshot snapshot) {
        RuntimeTraceContext.replay((RuntimeTraceContext.TraceSnapshot) snapshot);
    }

    public ContextScope activate(ContextSnapshot snapshot) {
        RuntimeTraceContext previous = RuntimeTraceContext.get();
        replay(snapshot);
        java.util.concurrent.atomic.AtomicBoolean closed =
                new java.util.concurrent.atomic.AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                if (previous == null) RuntimeTraceContext.unbind();
                else RuntimeTraceContext.bind(previous);
                snapshot.complete();
            }
        };
    }

    public boolean suppressed() {
        return CaptureSuppression.isSuppressed();
    }

    public String logTraceId() {
        return LensLogContext.currentTraceId();
    }

    public String resolveSource(String type, String file) {
        return SourcePathResolver.resolve(type, file);
    }

    public void semanticPush() {
        SqlContext.push();
    }

    public void semanticPop() {
        SqlContext.pop();
    }

    public void semanticClear() {
        SqlContext.clear();
    }

    public void semanticSet(String key, Object value) {
        SqlContext.set(key, value);
    }

    public Object semanticGet(String key) {
        return SqlContext.get(key);
    }

    public Object semanticRemove(String key) {
        return SqlContext.remove(key);
    }
}
