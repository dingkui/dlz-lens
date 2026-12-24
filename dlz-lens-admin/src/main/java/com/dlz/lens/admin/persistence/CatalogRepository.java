package com.dlz.lens.admin.persistence;

import com.dlz.lens.admin.analysis.StoryCatalogSnapshot;
import com.dlz.lens.admin.analysis.StoryFamily;
import com.dlz.lens.admin.analysis.StoryRevision;
import com.dlz.lens.admin.analysis.StoryStore;
import com.dlz.lens.admin.analysis.StoryType;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One atomic catalog document, bounded by type/revision count and age. */
public final class CatalogRepository implements StoryStore {
    public static final String NAMESPACE = "catalog";
    public static final String DOCUMENT_ID = "snapshot";
    private final EvidenceDatabase database;
    private final ObjectMapper mapper = new ObjectMapper();
    private final int maxTypes;
    private final int maxRevisions;
    private final int retentionDays;
    private boolean closed;

    private int familyCount, typeCount, revisionCount;

    public CatalogRepository(
            EvidenceDatabase database, int maxTypes, int maxRevisions, int retentionDays) {
        if (database == null) throw new IllegalArgumentException("Console database is required");
        if (maxTypes < 1 || maxRevisions < 1 || retentionDays < 1)
            throw new IllegalArgumentException(
                    "Catalog capacities and retentionDays must be positive");
        this.database = database;
        this.maxTypes = maxTypes;
        this.maxRevisions = maxRevisions;
        this.retentionDays = retentionDays;
    }

    @Override
    public synchronized StoryCatalogSnapshot load() throws Exception {
        ensureOpen();
        String json = database.get(NAMESPACE, DOCUMENT_ID);
        StoryCatalogSnapshot snapshot;
        if (json != null) snapshot = mapper.readValue(json, StoryCatalogSnapshot.class);
        else {
            snapshot = new StoryCatalogSnapshot();
        }
        if (snapshot.getSchemaVersion() != 1)
            throw new IllegalStateException(
                    "Unsupported Lens catalog snapshot schema version: "
                            + snapshot.getSchemaVersion());
        snapshot = retained(snapshot);
        rememberCounts(snapshot);
        return snapshot;
    }

    @Override
    public synchronized void save(StoryCatalogSnapshot snapshot) throws Exception {
        ensureOpen();
        if (snapshot != null && snapshot.getSchemaVersion() != 1)
            throw new IllegalArgumentException(
                    "Unsupported Lens catalog snapshot schema version: "
                            + snapshot.getSchemaVersion());
        StoryCatalogSnapshot bounded =
                retained(snapshot == null ? new StoryCatalogSnapshot() : snapshot);
        database.put(
                NAMESPACE,
                DOCUMENT_ID,
                mapper.writeValueAsString(bounded),
                System.currentTimeMillis());
        rememberCounts(bounded);
    }

    private StoryCatalogSnapshot retained(StoryCatalogSnapshot original) {
        long cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L;
        StoryCatalogSnapshot bounded = new StoryCatalogSnapshot();
        List<StoryType> types = new ArrayList<>();
        for (StoryType type : safe(original.getTypes()))
            if (type != null && (type.getLastSeen() <= 0 || type.getLastSeen() >= cutoff))
                types.add(type);
        types.sort(
                Comparator.comparingLong(StoryType::getLastSeen)
                        .reversed()
                        .thenComparing(
                                StoryType::getStoryTypeId,
                                Comparator.nullsLast(Comparator.naturalOrder())));
        if (types.size() > maxTypes) types = new ArrayList<>(types.subList(0, maxTypes));
        Set<String> typeIds = new HashSet<>(), familyIds = new HashSet<>();
        for (StoryType type : types) {
            typeIds.add(type.getStoryTypeId());
            familyIds.add(type.getFamilyId());
        }
        List<StoryRevision> revisions = new ArrayList<>();
        for (StoryRevision revision : safe(original.getRevisions()))
            if (revision != null
                    && typeIds.contains(revision.getStoryTypeId())
                    && (revision.getLastSeen() <= 0 || revision.getLastSeen() >= cutoff))
                revisions.add(revision);
        revisions.sort(
                Comparator.comparingLong(StoryRevision::getLastSeen)
                        .reversed()
                        .thenComparing(
                                StoryRevision::getRevisionId,
                                Comparator.nullsLast(Comparator.naturalOrder())));
        if (revisions.size() > maxRevisions)
            revisions = new ArrayList<>(revisions.subList(0, maxRevisions));
        List<StoryFamily> families = new ArrayList<>();
        for (StoryFamily family : safe(original.getFamilies()))
            if (family != null && familyIds.contains(family.getFamilyId())) families.add(family);
        bounded.setFamilies(families);
        bounded.setTypes(types);
        bounded.setRevisions(revisions);
        List<String> observed = safe(original.getObservedInstances());
        bounded.setObservedInstances(
                new ArrayList<>(
                        observed.subList(
                                Math.max(
                                        0,
                                        observed.size()
                                                - com.dlz.lens.admin.analysis.StoryCatalog
                                                        .MAX_OBSERVED_INSTANCES),
                                observed.size())));
        List<String> batches = safe(original.getAcceptedBatches());
        bounded.setAcceptedBatches(
                new ArrayList<>(
                        batches.subList(Math.max(0, batches.size() - 10000), batches.size())));
        return bounded;
    }

    private <T> List<T> safe(List<T> values) {
        return values == null ? Collections.emptyList() : values;
    }

    private void rememberCounts(StoryCatalogSnapshot snapshot) {
        familyCount = snapshot.getFamilies().size();
        typeCount = snapshot.getTypes().size();
        revisionCount = snapshot.getRevisions().size();
    }

    @Override
    public synchronized Map<String, Object> diagnostics() {
        Map<String, Object> result = new LinkedHashMap<>(database.diagnostics());
        result.put("families", familyCount);
        result.put("types", typeCount);
        result.put("revisions", revisionCount);
        result.put("retentionDays", retentionDays);
        result.put("maxTypes", maxTypes);
        result.put("maxRevisions", maxRevisions);
        result.put("storyStoreClosed", closed);
        return result;
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Lens catalog store is closed");
    }

    /** Shared database belongs to the Console persistence runtime. */
    @Override
    public synchronized void close() {
        closed = true;
    }
}
