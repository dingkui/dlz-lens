package com.dlz.lens.logback;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.dlz.lens.protocol.plugin.CaptureContexts;
import com.dlz.lens.protocol.plugin.CaptureService;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.protocol.model.SourceAnchorProvenance;
import com.dlz.lens.protocol.model.SourceAnchorRole;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.protocol.plugin.TraceContext;
import com.dlz.lens.protocol.plugin.ContextSnapshot;

/** Captures only the immutable message template; formatted arguments and MDC are deliberately excluded. */
public class LensLogbackAppender extends AppenderBase<ILoggingEvent> {
    private final CaptureService collector;
    private final Level minLevel;

    public LensLogbackAppender(CaptureService collector, Level minLevel) {
        this.collector = collector;
        this.minLevel = minLevel == null ? Level.WARN : minLevel;
        setName("DLZ_LENS_STORY");
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (event == null || event.getLevel().toInt() < minLevel.toInt()
                || CaptureContexts.current() == null || CaptureContexts.isSuppressed()) return;
        String loggerName = event.getLoggerName();
        if (loggerName != null && (loggerName.startsWith("com.dlz.lens.")
                || loggerName.startsWith("ch.qos.logback."))) return;

        try {
        CaptureRecord record = collector.newRecord(ExecuteType.LOG, event.getMessage(), 0);
        record.setOperationType(event.getLevel().levelStr);
        record.setSourceAnchors(loggingAnchor(record));
        record.setCostMs(0);
        collector.collect(record);
        } catch (Throwable ignored) { collector.captureFailed("logback"); }
    }

    private SourceAnchorSet loggingAnchor(CaptureRecord record) {
        SourceAnchorSet result = SourceAnchorSet.empty();
        if (record.getCaller() == null) return result;
        SourceAnchor anchor = new SourceAnchor();
        anchor.setRole(SourceAnchorRole.BUSINESS_ORIGIN);
        anchor.setProvenance(SourceAnchorProvenance.LOGGING_EVENT);
        anchor.setClassName(record.getCaller().getClassName());
        anchor.setMethodName(record.getCaller().getMethodName());
        anchor.setFileName(record.getCaller().getFileName());
        anchor.setLineNumber(record.getCaller().getLineNumber());
        anchor.setConfidence(0.85);
        anchor.setSelectionReason("Synchronous Logback call site while a story context is active");
        result.add(anchor);
        return result;
    }
}
