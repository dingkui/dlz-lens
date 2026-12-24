package com.dlz.lens.client.capture;

import com.dlz.lens.client.context.LensLogContext;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.protocol.model.TriggerType;
import org.slf4j.MDC;

import java.util.regex.Pattern;

/** Wrap one synchronous handler invocation, not the consumer loop or blocking poll. */
public final class LensTasks {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_$.-]{1,240}");
    private static final Pattern TRACE = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private final ClientCaptureRuntime runtime;

    public LensTasks(ClientCaptureRuntime runtime) {
        this.runtime = runtime;
    }

    @FunctionalInterface
    public interface Action<T, E extends Throwable> {
        T invoke() throws E;
    }

    public void run(TriggerType type, String name, String correlationId, Runnable action) {
        call(type, name, correlationId, () -> { action.run(); return null; });
    }

    /** Pass only opaque correlation IDs; retries get separate story IDs. */
    public <T, E extends Throwable> T call(TriggerType type, String name, String correlationId,
                                          Action<T, E> action) throws E {
        if (runtime == null || !runtime.isStarted() || CaptureSuppression.isSuppressed()
                || type == null || type == TriggerType.HTTP || name == null || !NAME.matcher(name).matches())
            return action.invoke();

        RuntimeTraceContext parent = RuntimeTraceContext.get();
        String traceId = correlationId != null && TRACE.matcher(correlationId).matches()
                ? correlationId : RuntimeTraceContext.currentTraceId();
        RuntimeTraceContext context = new RuntimeTraceContext(traceId);
        context.setTriggerType(type);
        context.setRouteTemplate("/task/" + name);
        int split = name.lastIndexOf('.');
        if (split > 0) context.setEntryClassName(name.substring(0, split));
        context.setEntryMethodName(name.substring(split + 1));
        String previous = MDC.get(LensLogContext.TRACE_ID);
        RuntimeTraceContext.bind(context);
        Throwable failure = null;
        try {
            LensLogContext.put(context.getTraceId());
            return action.invoke();
        } catch (Throwable error) {
            failure = error;
            throw error;
        } finally {
            try {
                runtime.completeTrace(context, 0, failure);
            } catch (RuntimeException ignored) {
                // Telemetry must never mask the handler result or trigger a retry.
            } finally {
                if (parent == null) RuntimeTraceContext.unbind();
                else RuntimeTraceContext.bind(parent);
                LensLogContext.put(previous);
            }
        }
    }
}
