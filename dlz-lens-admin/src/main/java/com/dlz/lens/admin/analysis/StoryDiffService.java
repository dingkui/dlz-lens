package com.dlz.lens.admin.analysis;

import java.util.*;

/**
 * 确定性谱系与三层差异服务：根据相似度提出谱系（SAME/EVOLVED/SPLIT/MERGED 等），但相似度只用于建议谱系、绝不改变 Type 的精确身份。
 *
 * <p>比较维度：行为（规范 token 序列首个差异点）、实现（来源锚点）、指标（耗时/错误率/计数等变化）以及 Finding 新增与解决。</p>
 */
public class StoryDiffService {
    private static final double EVOLVED_THRESHOLD = 0.60;
    private static final double METRIC_CHANGE_RATIO = 0.20;

    public StoryDiff compare(StoryCatalog catalog, String beforeBuildId, String afterBuildId) {
        Objects.requireNonNull(catalog, "catalog");
        synchronized (catalog) { return compareLocked(catalog, beforeBuildId, afterBuildId); }
    }
    private StoryDiff compareLocked(StoryCatalog catalog, String beforeBuildId, String afterBuildId) {
        StoryDiff diff = new StoryDiff();
        diff.setBeforeBuildId(beforeBuildId);
        diff.setAfterBuildId(afterBuildId);
        Map<String, StoryRevision> before = byType(catalog.getRevisionsByBuild(beforeBuildId));
        Map<String, StoryRevision> after = byType(catalog.getRevisionsByBuild(afterBuildId));
        if (before.isEmpty() || after.isEmpty()) {
            diff.setComparable(false);
            diff.setComparabilityReason("one build has no complete baseline observations");
        }
        Set<String> beforeVersions = normalizerVersions(before.values());
        Set<String> afterVersions = normalizerVersions(after.values());
        if (beforeVersions.size() != 1 || afterVersions.size() != 1 || beforeVersions.contains("")
                || !beforeVersions.equals(afterVersions)) {
            diff.setComparable(false);
            diff.setComparabilityReason("normalizer versions are not comparable");
        }

        Set<String> matchedBefore = new HashSet<>();
        Set<String> matchedAfter = new HashSet<>();
        for (String typeId : before.keySet()) {
            if (!after.containsKey(typeId)) continue;
            StoryType type = catalog.getType(typeId);
            StoryChange change = base(type, type);
            StoryRevision left = before.get(typeId);
            StoryRevision right = after.get(typeId);
            boolean implementationChanged = !Objects.equals(left.getImplementationHash(), right.getImplementationHash());
            change.setLineageKind(implementationChanged ? LineageKind.IMPLEMENTATION_MOVED : LineageKind.SAME);
            change.setSimilarity(1.0);
            change.setImplementationChanged(implementationChanged);
            applyMetrics(change, left, right);
            applyFindings(change, left, right);
            applySourceAnchors(change, left, right);
            diff.getChanges().add(change);
            matchedBefore.add(typeId);
            matchedAfter.add(typeId);
        }

        List<StoryType> oldUnmatched = unmatchedTypes(catalog, before.keySet(), matchedBefore);
        List<StoryType> newUnmatched = unmatchedTypes(catalog, after.keySet(), matchedAfter);
        Map<String, List<StoryType>> oldMatches = new HashMap<>();
        Map<String, List<StoryType>> newMatches = new HashMap<>();
        for (StoryType oldType : oldUnmatched) {
            for (StoryType newType : newUnmatched) {
                if (!Objects.equals(oldType.getFamilyId(), newType.getFamilyId())) continue;
                double score = similarity(oldType.getCanonicalTokens(), newType.getCanonicalTokens());
                if (score >= EVOLVED_THRESHOLD) {
                    oldMatches.computeIfAbsent(oldType.getStoryTypeId(), k -> new ArrayList<>()).add(newType);
                    newMatches.computeIfAbsent(newType.getStoryTypeId(), k -> new ArrayList<>()).add(oldType);
                }
            }
        }

        for (StoryType oldType : oldUnmatched) {
            List<StoryType> candidates = oldMatches.get(oldType.getStoryTypeId());
            if (candidates == null || candidates.isEmpty()) {
                StoryChange change = base(oldType, null);
                change.setLineageKind(LineageKind.UNOBSERVED);
                diff.getChanges().add(change);
                continue;
            }
            for (StoryType newType : candidates) {
                StoryChange change = base(oldType, newType);
                List<StoryType> reverse = newMatches.get(newType.getStoryTypeId());
                if (candidates.size() > 1) change.setLineageKind(LineageKind.SPLIT);
                else if (reverse != null && reverse.size() > 1) change.setLineageKind(LineageKind.MERGED);
                else change.setLineageKind(LineageKind.EVOLVED);
                change.setSimilarity(similarity(oldType.getCanonicalTokens(), newType.getCanonicalTokens()));
                change.setBehaviorChanged(true);
                applyFirstDivergence(change, oldType.getCanonicalTokens(), newType.getCanonicalTokens());
                applyMetrics(change, before.get(oldType.getStoryTypeId()), after.get(newType.getStoryTypeId()));
                applyFindings(change, before.get(oldType.getStoryTypeId()), after.get(newType.getStoryTypeId()));
                applySourceAnchors(change, before.get(oldType.getStoryTypeId()), after.get(newType.getStoryTypeId()));
                applyDivergenceAnchors(change, oldType, newType,
                        before.get(oldType.getStoryTypeId()), after.get(newType.getStoryTypeId()));
                diff.getChanges().add(change);
                matchedAfter.add(newType.getStoryTypeId());
            }
        }
        for (StoryType newType : newUnmatched) {
            if (matchedAfter.contains(newType.getStoryTypeId())) continue;
            StoryChange change = base(null, newType);
            change.setLineageKind(LineageKind.ADDED);
            change.setBehaviorChanged(true);
            diff.getChanges().add(change);
        }
        return diff;
    }

    private Map<String, StoryRevision> byType(List<StoryRevision> revisions) {
        Map<String, StoryRevision> result = new LinkedHashMap<>();
        for (StoryRevision revision : revisions) result.put(revision.getStoryTypeId(), revision);
        return result;
    }

    private List<StoryType> unmatchedTypes(StoryCatalog catalog, Set<String> all, Set<String> matched) {
        List<StoryType> result = new ArrayList<>();
        for (String id : all) if (!matched.contains(id) && catalog.getType(id) != null) result.add(catalog.getType(id));
        return result;
    }

    private StoryChange base(StoryType before, StoryType after) {
        StoryChange result = new StoryChange();
        result.setFamilyId(before != null ? before.getFamilyId() : after == null ? null : after.getFamilyId());
        result.setBeforeStoryTypeId(before == null ? null : before.getStoryTypeId());
        result.setAfterStoryTypeId(after == null ? null : after.getStoryTypeId());
        return result;
    }

    private double similarity(List<String> left, List<String> right) {
        Set<String> a = new HashSet<>(left == null ? Collections.emptyList() : left);
        Set<String> b = new HashSet<>(right == null ? Collections.emptyList() : right);
        if (a.isEmpty() && b.isEmpty()) return 1.0;
        Set<String> intersection = new HashSet<>(a); intersection.retainAll(b);
        Set<String> union = new HashSet<>(a); union.addAll(b);
        return union.isEmpty() ? 0 : (double) intersection.size() / union.size();
    }

    private void applyFirstDivergence(StoryChange change, List<String> left, List<String> right) {
        int max = Math.max(left.size(), right.size());
        for (int i = 0; i < max; i++) {
            String a = i < left.size() ? left.get(i) : null;
            String b = i < right.size() ? right.get(i) : null;
            if (!Objects.equals(a, b)) {
                change.setFirstDivergenceIndex(i);
                change.setBeforeToken(a);
                change.setAfterToken(b);
                return;
            }
        }
    }

    private void applyMetrics(StoryChange change, StoryRevision before, StoryRevision after) {
        if (before == null || after == null) return;
        long leftAvg = before.getAverageDurationMs();
        long rightAvg = after.getAverageDurationMs();
        double leftErrors = rate(before);
        double rightErrors = rate(after);
        change.setBeforeAverageDurationMs(leftAvg);
        change.setAfterAverageDurationMs(rightAvg);
        change.setBeforeErrorRate(leftErrors);
        change.setAfterErrorRate(rightErrors);
        double durationRatio = leftAvg == 0 ? (rightAvg == 0 ? 0 : 1) : Math.abs((double) rightAvg - leftAvg) / leftAvg;
        boolean changed = durationRatio >= METRIC_CHANGE_RATIO || Math.abs(rightErrors - leftErrors) >= 0.05;
        Set<String> metrics = new TreeSet<>();
        metrics.addAll(before.getMetricTotals().keySet());
        metrics.addAll(after.getMetricTotals().keySet());
        for (String metric : metrics) {
            double left = average(before, metric);
            double right = average(after, metric);
            double ratio = ratio(left, right);
            if (left != right && (ratio >= METRIC_CHANGE_RATIO || metric.endsWith(".count"))) {
                StoryMetricChange item = new StoryMetricChange();
                item.setMetric(metric);
                item.setBeforeValue(left);
                item.setAfterValue(right);
                item.setChangeRatio(ratio);
                change.getMetricChanges().add(item);
                changed = true;
            }
        }
        change.setMetricsChanged(changed);
    }

    private void applyFindings(StoryChange change, StoryRevision before, StoryRevision after) {
        if (before == null || after == null) return;
        Set<String> left = activeFindings(before);
        Set<String> right = activeFindings(after);
        for (String finding : right) if (!left.contains(finding)) change.getAddedFindings().add(finding);
        for (String finding : left) if (!right.contains(finding)) change.getResolvedFindings().add(finding);
        if (!change.getAddedFindings().isEmpty() || !change.getResolvedFindings().isEmpty()) {
            change.setMetricsChanged(true);
        }
    }

    private void applySourceAnchors(StoryChange change, StoryRevision before, StoryRevision after) {
        if (before != null) change.setBeforeSourceAnchors(copyAnchors(before.getSourceAnchors()));
        if (after != null) change.setAfterSourceAnchors(copyAnchors(after.getSourceAnchors()));
    }

    private void applyDivergenceAnchors(StoryChange change, StoryType before, StoryType after,
                                       StoryRevision beforeRevision, StoryRevision afterRevision) {
        int index = change.getFirstDivergenceIndex();
        if (index < 0) return;
        if (before != null && index < before.getCanonicalSteps().size()) {
            com.dlz.lens.protocol.model.SourceAnchorSet anchors = beforeRevision == null ? null
                    : beforeRevision.getStepSourceAnchors().get(before.getCanonicalSteps().get(index).getStepId());
            if (anchors != null && !anchors.getAnchors().isEmpty()) change.setBeforeSourceAnchors(copyAnchors(anchors));
        }
        if (after != null && index < after.getCanonicalSteps().size()) {
            com.dlz.lens.protocol.model.SourceAnchorSet anchors = afterRevision == null ? null
                    : afterRevision.getStepSourceAnchors().get(after.getCanonicalSteps().get(index).getStepId());
            if (anchors != null && !anchors.getAnchors().isEmpty()) change.setAfterSourceAnchors(copyAnchors(anchors));
        }
    }

    private com.dlz.lens.protocol.model.SourceAnchorSet copyAnchors(com.dlz.lens.protocol.model.SourceAnchorSet source) {
        com.dlz.lens.protocol.model.SourceAnchorSet copy = com.dlz.lens.protocol.model.SourceAnchorSet.empty();
        if (source != null) for (com.dlz.lens.protocol.model.SourceAnchor anchor : source.getAnchors()) copy.add(anchor);
        return copy;
    }

    private Set<String> activeFindings(StoryRevision revision) {
        Set<String> result = new TreeSet<>();
        for (Map.Entry<String, Long> entry : revision.getFindingObservationCounts().entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) result.add(entry.getKey());
        }
        return result;
    }

    private double average(StoryRevision revision, String metric) {
        if (revision.getObservationCount() == 0) return 0;
        return (double) revision.getMetricTotals().getOrDefault(metric, 0L) / revision.getObservationCount();
    }

    private double ratio(double before, double after) {
        if (before == 0) return after == 0 ? 0 : 1;
        return Math.abs(after - before) / Math.abs(before);
    }

    private Set<String> normalizerVersions(Collection<StoryRevision> revisions) {
        Set<String> versions = new TreeSet<>();
        for (StoryRevision revision : revisions) versions.add(revision.getNormalizerVersion() == null ? "" : revision.getNormalizerVersion());
        return versions;
    }

    private double rate(StoryRevision revision) {
        return revision.getObservationCount() == 0 ? 0 : (double) revision.getErrorCount() / revision.getObservationCount();
    }
}
