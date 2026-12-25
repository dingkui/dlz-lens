package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.admin.model.RuntimeEvent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 与协议无关的留存证据查询服务：供 REST 与 MCP 共用；按事件/故事 ID 获取或按条件搜索保留证据，结果做有界与脱敏。
 */
public final class EvidenceQueryService {
    private final AdminEventProcessor collector;
    public EvidenceQueryService(AdminEventProcessor collector) { this.collector = collector; }
    public Map<String, Object> get(String id) {
        RequestTrace trace = collector.getStorage().getTrace(id);
        if (trace == null) throw new InvestigationService.EvidenceNotFoundException();
        Map<String, Object> result = new LinkedHashMap<>();
        synchronized (trace) {
            result.put("schemaVersion", 2); result.put("instance", trace);
            result.put("events", trace.getRecords().stream().map(RuntimeEvent::from).collect(Collectors.toList()));
            result.put("baselineEligible", trace.isBaselineEligible() && trace.isEvidenceFinalized());
            result.put("compiledStory", collector.getStoryEngine().getCompiler().compile(trace,
                    TraceEvidenceSupport.buildFor(trace, collector.getStoryEngine().getBuildIdentity())));
        }
        return result;
    }
    public Map<String, Object> search(TraceSearchQuery query) {
        return new TraceSearchService(collector.getStorage(), collector.getStoryEngine().getCompiler(),
            collector.getStoryEngine().getBuildIdentity()).search(query);
    }
}
