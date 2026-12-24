package com.dlz.lens.admin.storage;

import com.dlz.lens.admin.model.RequestTrace;
import java.util.*;

/** One cleanup scope, shared by the journal, query indexes and story catalog. */
public final class RunCleanup {
    public final String app;
    public final boolean deleteEntries;
    private record Sample(String app, String id, long start) {}
    private final Map<String,Sample> latest = new HashMap<>();
    private final Map<String,Set<String>> retained = new HashMap<>();

    public RunCleanup(String app, boolean deleteEntries) {
        if ((app != null && app.isBlank()) || (deleteEntries && app == null))
            throw new IllegalArgumentException("Select an application first");
        this.app = app;
        this.deleteEntries = deleteEntries;
    }

    public boolean includes(String name) { return app == null || app.equals(name); }

    public void consider(RequestTrace trace) {
        if (!trace.isEvidenceFinalized() || deleteEntries || !includes(trace.getAppName())) return;
        String type = trace.getObservedTypeId();
        if (type == null && trace.getCatalogPathId() != null)
            type = com.dlz.lens.admin.analysis.StoryCompiler.storedType(trace,trace.getCatalogPathId());
        consider(trace.getAppName(),type,trace.getStoryInstanceId(),trace.getStartTime());
    }

    public void consider(String name, String type, String id, long start) {
        if (deleteEntries || !includes(name) || id == null || type == null || type.isBlank()) return;
        Sample old = latest.get(type);
        if (old != null && (old.start > start || old.start == start && old.id.compareTo(id) >= 0)) return;
        if (old != null) retained.get(old.app).remove(old.id);
        latest.put(type,new Sample(name,id,start));
        retained.computeIfAbsent(name,k -> new HashSet<>()).add(id);
    }

    public boolean remove(String name, String id) {
        return includes(name) && (id == null || !retained.getOrDefault(name, Collections.emptySet()).contains(id));
    }

    public String sample(String type) {
        Sample row = latest.get(type);
        return row == null ? null : row.id;
    }
    public int count() { return latest.size(); }
}
