package com.dlz.lens.admin.storage;

import com.dlz.lens.admin.model.RequestTrace;
import java.util.*;

/**
 * 统一清理作用域：供日志、查询索引与故事目录共享的一次清理批次。
 *
 * <p>通过 run 关联清理范围，按样本与上限控制删除/保留数量，并记录清理计数与采样信息。</p>
 */
public final class RunCleanup {
    private Set<String> selected;
    private Set<String> protectedIds=Set.of();
    public boolean selective(){return selected!=null;}
    public RunCleanup select(Set<String> ids){selected=Set.copyOf(ids);return this;}
    public RunCleanup protect(Set<String> ids){protectedIds=Set.copyOf(ids);return this;}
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
        if(id!=null && protectedIds.contains(id)) return false;
        if(selected!=null) return includes(name) && id!=null && selected.contains(id);
        return includes(name) && (id == null || !retained.getOrDefault(name, Collections.emptySet()).contains(id));
    }

    public String sample(String type) {
        Sample row = latest.get(type);
        return row == null ? null : row.id;
    }
    public int count() { return latest.size(); }
}
