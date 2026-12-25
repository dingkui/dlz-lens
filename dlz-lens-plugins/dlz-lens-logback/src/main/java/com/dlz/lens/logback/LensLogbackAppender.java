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

/**
 * Logback 故事日志采集 Appender：把活动请求中的 WARN / ERROR 日志模板关联到运行故事。
 *
 * <p>设计要点：</p>
 * <ul>
 *   <li><b>只采集不可变的日志模板</b>（{@code event.getMessage()}），刻意不采集格式化后的参数与 MDC，
 *       避免业务敏感数据/动态值落库；参数值如确实需要由上层另行处理；</li>
 *   <li>只在存在活动追踪上下文（{@code CaptureContexts.current() != null}）且未被抑制时采集，
 *       普通后台日志不会产生事件；</li>
 *   <li>忽略 Lens 自身与 Logback 内部 logger（{@code com.dlz.lens.*}、{@code ch.qos.logback.*}），
 *       防止“采集日志产生日志”的递归；</li>
 *   <li>级别默认 WARN 及以上（可配置），事件耗时记为 0；</li>
 *   <li>来源证据使用 LOGGING_EVENT 且置信度 0.85（同步调用点）；采集异常上报 {@code captureFailed("logback")}；</li>
 *   <li>作为普通 Logback Appender 接入，不改写业务日志输出。</li>
 * </ul>
 */
public class LensLogbackAppender extends AppenderBase<ILoggingEvent> {
    /** 采集服务 */
    private final CaptureService collector;
    /** 最低采集级别，默认 WARN */
    private final Level minLevel;

    /**
     * 构造 Appender。
     *
     * @param collector 采集服务
     * @param minLevel  最低日志级别，null 时默认 WARN
     */
    public LensLogbackAppender(CaptureService collector, Level minLevel) {
        this.collector = collector;
        this.minLevel = minLevel == null ? Level.WARN : minLevel;
        setName("DLZ_LENS_STORY");
    }

    /**
     * 追加一条日志事件：过滤级别、上下文与内部 logger 后，创建 LOG 记录并提交。
     * 任何采集异常都被捕获并上报降级，不影响日志输出链。
     */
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

    /**
     * 基于采集记录中解析出的调用方位置，构造 LOGGING_EVENT 来源锚点（BUSINESS_ORIGIN，置信度 0.85）。
     * 无调用方信息时返回空锚点集合。
     */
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