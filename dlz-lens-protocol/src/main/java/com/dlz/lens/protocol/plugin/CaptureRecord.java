package com.dlz.lens.protocol.plugin;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.*;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.*;

@Setter
public class CaptureRecord extends EventRecord {
    @Getter @JsonIgnore private transient Object[] paramArray;
    @JsonIgnore private transient StackTraceElement[] rawStackTrace;
    @Getter @JsonIgnore private transient int stackSkipDepth;
    @Getter @JsonIgnore private transient boolean priority;
    @Getter @JsonIgnore private transient String captureStackStrategy;
    @Getter @JsonIgnore private transient Boolean captureSamplingDecision;

    public StackTraceElement[] getRawStackTrace() {
        return rawStackTrace;
    }

    public void clearParamArray() {
        this.paramArray = null;
    }

    public void markFailed(Throwable t) {
        setSuccess(false);
        if (t == null) return;
        setErrorType(t.getClass().getSimpleName());
        String msg = t.getMessage();
        setErrorMessage(msg != null && msg.length() > 1000 ? msg.substring(0, 1000) : msg);
        setExceptionDetails(new ArrayList<>());
        setExceptionTruncated(false);
        captureException(t, "root", -1, new IdentityHashMap<Throwable, Boolean>());
    }

    private void captureException(
            Throwable error, String relation, int parent, Map<Throwable, Boolean> seen) {
        if (error == null) return;
        if (seen.put(error, Boolean.TRUE) != null || getExceptionDetails().size() >= 8) {
            setExceptionTruncated(true);
            return;
        }
        ExceptionDetail detail = new ExceptionDetail();
        detail.setType(error.getClass().getName());
        String message = error.getMessage();
        detail.setMessage(
                message != null && message.length() > 1000 ? message.substring(0, 1000) : message);
        detail.setRelation(relation);
        detail.setParentIndex(parent);
        StackTraceElement[] frames = error.getStackTrace();
        int count = Math.min(frames.length, 40);
        for (int i = 0; i < count; i++)
            detail.getStack().add(StackFrame.fromStackTraceElement(frames[i]));
        detail.setTruncated(frames.length > count || (message != null && message.length() > 1000));
        setExceptionTruncated(isExceptionTruncated() || detail.isTruncated());
        int index = getExceptionDetails().size();
        getExceptionDetails().add(detail);
        captureException(error.getCause(), "cause", index, seen);
        for (Throwable suppressed : error.getSuppressed()) {
            if (getExceptionDetails().size() >= 8) {
                setExceptionTruncated(true);
                break;
            }
            captureException(suppressed, "suppressed", index, seen);
        }
    }
}
