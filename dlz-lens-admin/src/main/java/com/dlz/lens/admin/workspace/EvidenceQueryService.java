package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.model.RuntimeEvent;
import com.dlz.lens.admin.model.RequestTrace;
import java.util.*;
import java.util.stream.Collectors;

/** Protocol-independent retained evidence query, shared by REST and MCP. */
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
