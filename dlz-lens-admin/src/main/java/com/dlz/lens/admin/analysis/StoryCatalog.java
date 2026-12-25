package com.dlz.lens.admin.analysis;

import com.dlz.lens.protocol.model.BuildIdentity;

import java.util.*;

/**
 * 线程安全的 Story 目录：按精确指纹维护 Family → Type → Revision 层次。
 *
 * <p>设计思路：</p>
 * <ul>
 * <li>只做精确指纹匹配，刻意不引入模糊匹配，保证同一行为路径的身份确定且可复现；</li>
 * <li>维护已接收批次与已观测实例集合，用于幂等与完整性判断；</li>
 * <li>按容量/时间驱逐旧 Type 与 Revision，并支持快照导出/恢复（用于持久化与重启恢复）。</li>
 * </ul>
 */
public class StoryCatalog {
    private final int maxTypes;
    private final Map<String, StoryFamily> families = new LinkedHashMap<>();
    private final Map<String, StoryType> types = new LinkedHashMap<>();
    private final Map<String, StoryRevision> revisions = new LinkedHashMap<>();
    public static final int MAX_OBSERVED_INSTANCES = 100000;
    private final Set<String> observedInstances = new LinkedHashSet<>();
    private final Set<String> acceptedBatches = new LinkedHashSet<>();

    public synchronized boolean hasAcceptedBatch(String id) {
        return acceptedBatches.contains(id);
    }

    public synchronized void acceptBatch(String id) {
        acceptedBatches.add(id);
        if (acceptedBatches.size() > 10000)
            acceptedBatches.remove(acceptedBatches.iterator().next());
    }

    public StoryCatalog() {
        this(5000);
    }

    public StoryCatalog(int maxTypes) {
        this.maxTypes = Math.max(100, maxTypes);
    }

    public synchronized boolean observe(StoryObservation observation, String normalizerVersion) {
        if (observation == null || !observation.isBaselineEligible()) return false;
        if (!observedInstances.add(observation.getStoryInstanceId())) return false;
        if (observedInstances.size() > MAX_OBSERVED_INSTANCES)
            observedInstances.remove(observedInstances.iterator().next());
        long time = observation.getObservedAt();

        StoryFamily family = families.get(observation.getFamilyId());
        if (family == null) {
            family = new StoryFamily();
            family.setFamilyId(observation.getFamilyId());
            family.setFamilyKey(observation.getFamilyKey());
            BuildIdentity build = observation.getBuildIdentity();
            family.setAppName(build == null ? "default" : build.getAppName());
            parseFamilyPresentation(family, observation.getFamilyKey());
            family.setFirstSeen(time);
            families.put(family.getFamilyId(), family);
        }

        StoryType type = types.get(observation.getStoryTypeId());
        if (type == null) {
            if (types.size() >= maxTypes) evictOldestType();
            type = new StoryType();
            type.setStoryTypeId(observation.getStoryTypeId());
            type.setFamilyId(observation.getFamilyId());
            type.setPathHash(observation.getPathHash());
            type.setVariantHash(observation.getVariantHash());
            type.setOutcome(observation.getOutcome());
            type.setCanonicalTokens(new ArrayList<>(observation.getCanonicalTokens()));
            type.setCanonicalSteps(persistentSteps(observation.getCanonicalSteps()));
            type.setSourceAnchors(persistentAnchors(observation.getSourceAnchors()));
            type.setSampleStoryInstanceId(observation.getStoryInstanceId());
            type.setFirstSeen(time);
            types.put(type.getStoryTypeId(), type);
            family.setTypeCount(family.getTypeCount() + 1);
        }
        type.setObservationCount(type.getObservationCount() + 1);
        if (observation.isError()) type.setErrorCount(type.getErrorCount() + 1);
        type.setLastSeen(time);
        family.setObservationCount(family.getObservationCount() + 1);
        family.setLastSeen(time);

        String buildId =
                observation.getBuildIdentity() == null
                        ? "default:dev:default"
                        : observation.getBuildIdentity().getBuildId();
        String revisionId = observation.getStoryTypeId() + "@" + buildId + "@" + normalizerVersion;
        StoryRevision revision = revisions.get(revisionId);
        if (revision == null) {
            revision = new StoryRevision();
            revision.setRevisionId(revisionId);
            revision.setStoryTypeId(observation.getStoryTypeId());
            revision.setFamilyId(observation.getFamilyId());
            revision.setBuildId(buildId);
            revision.setAppName(
                    observation.getBuildIdentity() == null
                            ? "default"
                            : observation.getBuildIdentity().getAppName());
            revision.setNormalizerVersion(normalizerVersion);
            revision.setImplementationHash(observation.getImplementationHash());
            revision.setSourceAnchors(persistentAnchors(observation.getSourceAnchors()));
            revision.setFirstSeen(time);
            revisions.put(revisionId, revision);
        }
        mergeAnchors(revision.getSourceAnchors(), observation.getSourceAnchors());
        for (StoryStep step : observation.getCanonicalSteps()) {
            com.dlz.lens.protocol.model.SourceAnchorSet stepAnchors =
                    revision.getStepSourceAnchors()
                            .computeIfAbsent(
                                    step.getStepId(),
                                    ignored -> com.dlz.lens.protocol.model.SourceAnchorSet.empty());
            mergeAnchors(stepAnchors, step.getSourceAnchors());
        }
        revision.setObservationCount(revision.getObservationCount() + 1);
        if (observation.isError()) revision.setErrorCount(revision.getErrorCount() + 1);
        revision.setTotalDurationMs(revision.getTotalDurationMs() + observation.getDurationMs());
        revision.setMaxDurationMs(
                Math.max(revision.getMaxDurationMs(), observation.getDurationMs()));
        String cohortKey =
                StoryCompiler.hash(
                        observation.getScenario()
                                + "|"
                                + observation.getInputLabel()
                                + "|"
                                + observation.getEnvironment());
        StoryCohortMetrics cohort = revision.getCohorts().get(cohortKey);
        if (cohort == null && revision.getCohorts().size() < 128) {
            cohort = new StoryCohortMetrics();
            cohort.setScenario(observation.getScenario());
            cohort.setInputLabel(observation.getInputLabel());
            cohort.setEnvironment(observation.getEnvironment());
            revision.getCohorts().put(cohortKey, cohort);
        }
        if (cohort != null) cohort.observe(observation);
        else revision.setCohortOverflowCount(revision.getCohortOverflowCount() + 1);
        for (Map.Entry<String, Long> metric : observation.getMetrics().entrySet()) {
            revision.getMetricTotals()
                    .put(
                            metric.getKey(),
                            revision.getMetricTotals().getOrDefault(metric.getKey(), 0L)
                                    + metric.getValue());
            revision.getMetricMaximums()
                    .put(
                            metric.getKey(),
                            Math.max(
                                    revision.getMetricMaximums().getOrDefault(metric.getKey(), 0L),
                                    metric.getValue()));
        }
        for (StoryFinding finding : observation.getFindings()) {
            revision.getFindingObservationCounts()
                    .put(
                            finding.getKey(),
                            revision.getFindingObservationCounts()
                                            .getOrDefault(finding.getKey(), 0L)
                                    + 1);
        }
        for (Map.Entry<String, Long> variant : observation.getQueryVariantCounts().entrySet()) {
            revision.getQueryVariantCounts()
                    .put(
                            variant.getKey(),
                            revision.getQueryVariantCounts().getOrDefault(variant.getKey(), 0L)
                                    + variant.getValue());
        }
        revision.getQueryVariantSignatures().putAll(observation.getQueryVariantSignatures());
        revision.setLastSeen(time);
        return true;
    }

    private void evictOldestType() {
        StoryType oldest = null;
        for (StoryType candidate : types.values()) {
            if (oldest == null || candidate.getLastSeen() < oldest.getLastSeen())
                oldest = candidate;
        }
        if (oldest == null) return;
        types.remove(oldest.getStoryTypeId());
        final String removedId = oldest.getStoryTypeId();
        revisions.values().removeIf(revision -> removedId.equals(revision.getStoryTypeId()));
        StoryFamily family = families.get(oldest.getFamilyId());
        if (family != null) family.setTypeCount(Math.max(0, family.getTypeCount() - 1));
    }

    private void parseFamilyPresentation(StoryFamily family, String key) {
        String[] parts = key == null ? new String[0] : key.split("\\|", -1);
        if (parts.length >= 5) {
            family.setRouteTemplate(parts[3]);
            family.setEntryPoint(parts[4]);
        }
    }

    private com.dlz.lens.protocol.model.SourceAnchorSet persistentAnchors(
            com.dlz.lens.protocol.model.SourceAnchorSet source) {
        com.dlz.lens.protocol.model.SourceAnchorSet result =
                com.dlz.lens.protocol.model.SourceAnchorSet.empty();
        if (source == null) return result;
        for (com.dlz.lens.protocol.model.SourceAnchor anchor : source.getAnchors()) {
            com.dlz.lens.protocol.model.SourceAnchor copy =
                    new com.dlz.lens.protocol.model.SourceAnchor();
            copy.setRole(anchor.getRole());
            copy.setProvenance(anchor.getProvenance());
            copy.setClassName(anchor.getClassName());
            copy.setMethodName(anchor.getMethodName());
            copy.setDescriptor(anchor.getDescriptor());
            copy.setFileName(anchor.getFileName());
            copy.setRepoRelativePath(anchor.getRepoRelativePath());
            copy.setLineNumber(anchor.getLineNumber());
            copy.setConfidence(anchor.getConfidence());
            copy.setSelectionReason(anchor.getSelectionReason());
            result.add(copy);
        }
        return result;
    }

    private List<StoryStep> persistentSteps(List<StoryStep> source) {
        List<StoryStep> result = new ArrayList<>();
        if (source == null) return result;
        for (StoryStep item : source) {
            StoryStep copy = new StoryStep();
            copy.setStepId(item.getStepId());
            copy.setLaneId(item.getLaneId());
            copy.setToken(item.getToken());
            copy.setParentStepIds(item.getParentStepIds());
            copy.setOccurrenceCount(item.getOccurrenceCount());
            copy.setTotalDurationMs(item.getTotalDurationMs());
            copy.setMaxDurationMs(item.getMaxDurationMs());
            copy.setSourceAnchors(persistentAnchors(item.getSourceAnchors()));
            result.add(copy);
        }
        return result;
    }

    private void mergeAnchors(
            com.dlz.lens.protocol.model.SourceAnchorSet target,
            com.dlz.lens.protocol.model.SourceAnchorSet source) {
        if (target == null || source == null) return;
        for (com.dlz.lens.protocol.model.SourceAnchor anchor :
                persistentAnchors(source).getAnchors()) target.add(anchor);
    }

    public synchronized StoryCatalogSnapshot snapshot() {
        StoryCatalogSnapshot snapshot = new StoryCatalogSnapshot();
        snapshot.setFamilies(new ArrayList<>(families.values()));
        snapshot.setTypes(new ArrayList<>(types.values()));
        snapshot.setRevisions(new ArrayList<>(revisions.values()));
        snapshot.setObservedInstances(new ArrayList<>(observedInstances));
        snapshot.setAcceptedBatches(new ArrayList<>(acceptedBatches));
        return snapshot;
    }

    public synchronized void cleanup(com.dlz.lens.admin.storage.RunCleanup plan) {
        Set<String> affected = new HashSet<>();
        for (var family : families.values())
            if (plan.includes(family.getAppName())) affected.add(family.getFamilyId());
        if (plan.deleteEntries) {
            revisions.values().removeIf(r -> affected.contains(r.getFamilyId()) || plan.includes(r.getAppName()));
            types.values().removeIf(t -> affected.contains(t.getFamilyId()));
            families.keySet().removeAll(affected);
        } else {
            for (var type : types.values()) if (affected.contains(type.getFamilyId()))
                type.setSampleStoryInstanceId(plan.sample(type.getStoryTypeId()));
        }
    }

    public synchronized void clear() {
        families.clear();
        types.clear();
        revisions.clear();
        observedInstances.clear();
        acceptedBatches.clear();
    }

    public synchronized void restore(StoryCatalogSnapshot snapshot) {
        if (snapshot == null) return;
        families.clear();
        types.clear();
        revisions.clear();
        observedInstances.clear();
        acceptedBatches.clear();
        if (snapshot.getAcceptedBatches() != null) {
            List<String> batches = snapshot.getAcceptedBatches();
            acceptedBatches.addAll(
                    batches.subList(Math.max(0, batches.size() - 10000), batches.size()));
        }
        if (snapshot.getObservedInstances() != null) {
            List<String> ids = snapshot.getObservedInstances();
            observedInstances.addAll(
                    ids.subList(Math.max(0, ids.size() - MAX_OBSERVED_INSTANCES), ids.size()));
        }
        if (snapshot.getFamilies() != null)
            for (StoryFamily item : snapshot.getFamilies()) families.put(item.getFamilyId(), item);
        if (snapshot.getTypes() != null)
            for (StoryType item : snapshot.getTypes()) types.put(item.getStoryTypeId(), item);
        if (snapshot.getRevisions() != null)
            for (StoryRevision item : snapshot.getRevisions())
                revisions.put(item.getRevisionId(), item);
    }

    public synchronized List<StoryFamily> getFamilies() {
        return new ArrayList<>(families.values());
    }

    public synchronized List<StoryType> getTypes() {
        return new ArrayList<>(types.values());
    }

    public synchronized List<StoryRevision> getRevisions() {
        return new ArrayList<>(revisions.values());
    }

    public synchronized StoryFamily getFamily(String id) {
        return families.get(id);
    }

    public synchronized StoryType getType(String id) {
        return types.get(id);
    }

    public synchronized StoryRevision getRevision(String id) {
        return revisions.get(id);
    }

    public synchronized List<StoryType> getTypesByFamily(String familyId) {
        List<StoryType> result = new ArrayList<>();
        for (StoryType type : types.values())
            if (familyId.equals(type.getFamilyId())) result.add(type);
        return result;
    }

    public synchronized List<StoryRevision> getRevisionsByBuild(String buildId) {
        List<StoryRevision> result = new ArrayList<>();
        for (StoryRevision revision : revisions.values())
            if (buildId.equals(revision.getBuildId())) result.add(revision);
        return result;
    }
}
