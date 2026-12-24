package com.dlz.lens.admin.workspace;

import com.dlz.lens.protocol.model.SourceAnchor;
import com.dlz.lens.admin.analysis.FindingKind;
import com.dlz.lens.admin.analysis.StoryFinding;
import com.dlz.lens.admin.analysis.StoryObservation;
import com.dlz.lens.admin.model.RequestTrace;
import java.io.IOException;
import java.time.Instant;
import java.util.*;

/** Readable issue material built only from the same conservative saved snapshots used by comparison. */
public class InvestigationReportService {
    private final InvestigationService investigation;
    public InvestigationReportService(InvestigationService investigation) { this.investigation = investigation; }

    public String report(String savedId, String afterSavedId) throws IOException {
        SavedStory before = investigation.saved(savedId);
        SavedStory after = afterSavedId == null || afterSavedId.trim().isEmpty() ? null : investigation.saved(afterSavedId);
        return render(before,after);
    }

    public String preview(String id) throws IOException {
        SavedStory sample=investigation.live(id);
        sample.setTitle("现场 " + id);
        return render(sample,null);
    }

    private String render(SavedStory before, SavedStory after) {
        StringBuilder out = new StringBuilder("# Lens 排障材料\n\n");
        out.append("标题：").append(InvestigationPrivacy.markdown(before.getTitle())).append("\n\n")
                .append("这是已脱敏的运行证据摘要。未观察到不等于没有发生；本材料尚未验证业务断言。\n\n");
        out.append("## 请求与版本\n\n"); appendRequest(out, before, "观察 / 修改前");
        if (after != null) appendRequest(out, after, "修改后");
        out.append("## 诊断事实与检查方向\n\n"); appendFindings(out, before);
        out.append("## 源码位置\n\n"); appendSources(out, investigation.compile(before));
        out.append("\n文件名和行号是导航提示，请使用与运行版本一致的源码。绝对文件路径、参数原值和可执行 SQL 不包含在本材料中。\n\n");
        if (after != null) {
            Map<String, Object> comparison = investigation.compare(before, after);
            out.append("## 修改前后观察\n\n状态：").append(comparison.get("status")).append("\n\n");
            if (Boolean.TRUE.equals(comparison.get("canCompare"))) {
            out.append("| 指标 | 修改前 | 修改后 | 变化（后减前） |\n| --- | ---: | ---: | ---: |\n");
            @SuppressWarnings("unchecked") List<Map<String, Object>> metrics = (List<Map<String, Object>>) comparison.get("metrics");
            for (Map<String, Object> metric : metrics) out.append("| ").append(InvestigationPrivacy.markdown(metric.get("label")))
                    .append(" | ").append(metric.get("before")).append(" | ").append(metric.get("after"))
                    .append(" | ").append(metric.get("delta")).append(" |\n");
            @SuppressWarnings("unchecked") Map<String, List<String>> findings = (Map<String, List<String>>) comparison.get("findings");
            out.append("\n新增线索：").append(join(findings.get("added")))
                    .append("\n\n本次未再次观察到：").append(join(findings.get("resolved")))
                    .append("\n\n仍然观察到：").append(join(findings.get("remaining"))).append("\n\n");
            @SuppressWarnings("unchecked") Map<String, Object> divergence = (Map<String, Object>) comparison.get("firstDivergence");
            if (divergence == null) out.append("归一化执行路线没有观察到首次分歧；重复次数变化仍可能体现在指标中。\n\n");
            else {
                out.append("首次路线分歧位于归一化步骤索引 ").append(divergence.get("index"))
                        .append("（从 0 开始）。\n\n");
                appendDivergence(out, "修改前", divergence.get("before"));
                appendDivergence(out, "修改后", divergence.get("after"));
            }
            } else out.append("**比较条件不成立或证据不完整，不计算修改结论。**双方基本请求和已观察诊断仅供核对现场。\n\n");
            out.append("### 判断边界\n\n");
            for (Object note : (List<?>) comparison.get("notes")) out.append("- ").append(InvestigationPrivacy.markdown(note)).append('\n');
            out.append("\n### 修改后诊断事实\n\n"); appendFindings(out, after);
            out.append("### 修改后源码位置\n\n"); appendSources(out, investigation.compile(after));
        }
        out.append("\n## 建议验证\n\n")
                .append("1. 记录复现步骤、预期业务结果和实际结果；将它们补充到提交的问题说明中。\n")
                .append("2. 确认接口、应用、输入、场景和环境一致，分别保存修改前与修改后的请求。\n")
                .append("3. 多次执行，检查响应数据、数据库结果和已有测试断言；单次耗时变化不能证明性能改善。\n")
                .append("4. 若需要正式验收，补齐场景标签和足够样本，再执行 Story Acceptance 规则。\n")
                .append("5. 检查丢弃、截断、异步超时与源码版本。采集到的 IO 耗时可能重叠，不能直接相加为请求耗时。\n");
        return out.toString();
    }

    private void appendRequest(StringBuilder out, SavedStory saved, String heading) {
        RequestTrace trace = saved.getInstance(); Map<String, Object> summary = investigation.summary(saved);
        out.append("### ").append(heading).append("\n\n")
                .append("- 接口：").append(summary.get("method")).append(' ').append(escapeRoute((String) summary.get("route"))).append('\n')
                .append("- 请求实例：").append(InvestigationPrivacy.markdown(summary.get("storyInstanceId"))).append('\n')
                .append("- 时间（UTC）：").append(trace.getStartTime() > 0 ? Instant.ofEpochMilli(trace.getStartTime()) : "未记录").append('\n')
                .append("- 应用 / 版本 / Build：").append(InvestigationPrivacy.markdown(summary.get("appName"))).append(" / ")
                .append(InvestigationPrivacy.markdown(summary.get("version"))).append(" / ").append(InvestigationPrivacy.markdown(summary.get("buildId"))).append('\n')
                .append("- HTTP 状态 / 请求耗时：").append(trace.getHttpStatus()).append(" / ").append(trace.getTotalCostMs()).append(" ms\n")
                .append("- 完整性：").append(trace.getCompleteness()).append("；最终归档：").append(trace.isEvidenceFinalized())
                .append("；已知丢弃：").append(trace.getDroppedEventCount()).append('\n')
                .append("- 输入 / 场景 / 环境：").append(label(summary.get("inputLabel"))).append(" / ")
                .append(label(summary.get("scenario"))).append(" / ").append(label(summary.get("environmentLabel"))).append("\n\n");
        if (!InvestigationService.complete(trace)) out.append("**证据不完整或尚未最终归档，不能作为修复结论。**\n\n");
        boolean truncated = trace.isRequestExceptionTruncated() || trace.getRecords().stream().anyMatch(r -> r.isExceptionTruncated());
        if (truncated) out.append("异常细节存在截断，需结合应用日志和已有测试确认。\n\n");
    }

    private void appendFindings(StringBuilder out, SavedStory saved) {
        StoryObservation story = investigation.compile(saved);
        if (story.getFindings().isEmpty()) {
            out.append("本次已采集事件中没有生成诊断线索；这不表示业务结果正确，也不表示所有操作都已被采集。\n\n");
            return;
        }
        for (StoryFinding finding : story.getFindings()) {
            out.append("- **").append(finding.getKind()).append("**：观察到 ").append(finding.getOccurrenceCount())
                    .append(" 次相关操作，已采集操作累计耗时 ").append(finding.getTotalDurationMs()).append(" ms。")
                    .append(suggestion(finding.getKind())).append('\n');
            if (!finding.getEvidence().isEmpty()) {
                out.append("  事件引用：");
                List<String> ids = new ArrayList<>(); finding.getEvidence().stream().limit(20)
                        .forEach(e -> ids.add(InvestigationPrivacy.text(e.getEventId())));
                out.append(join(ids)).append("。\n");
            }
            if (finding.isEvidenceTruncated()) out.append("  线索证据列表已截断，完整记录需在 Console 中核对。\n");
        }
        out.append("\n这些线索解释的是已观察事实，仍需通过源码与测试验证原因。操作耗时可能重叠，不能直接视为请求占比。\n\n");
    }
    private String suggestion(FindingKind kind) {
        if (kind == null) return "检查事件与源码。";
        switch (kind) {
            case N_PLUS_ONE: case REPEATED_QUERY: return "检查是否在循环中重复查询，以及是否可以批量读取或请求内复用。";
            case REDIS_REPEATED_READ: return "检查相同键的重复读取是否符合业务预期；字段参数尚未比较。";
            case TRANSACTION_RISK: return "检查事务内外部调用是否会延长锁持有时间。";
            case LONG_TRANSACTION: return "检查事务边界和耗时操作，确认提交、回滚路径。";
            case SLOW_SQL: return "结合执行计划与相同输入的重复测量检查慢查询。";
            case SLOW_METHOD: return "展开方法内的调用，检查等待和业务计算。";
            case SLOW_HTTP: return "检查下游响应、网络与超时设置；当前耗时范围以采集事件为准。";
            case SLOW_REDIS: return "检查 Redis 操作与网络耗时，重复测量确认。";
            case ROLLBACK: return "核对回滚是否为预期业务结果，并验证数据库状态。";
            case ERROR: return "定位失败事件和业务调用位置，检查异常链及业务断言。";
            default: return "检查事件与源码。";
        }
    }
    private void appendSources(StringBuilder out, StoryObservation story) {
        Set<String> shown = new LinkedHashSet<>();
        for (SourceAnchor anchor : story.getSourceAnchors().getAnchors()) {
            Map<String, Object> source = InvestigationPrivacy.source(anchor);
            String location = source.get("className") + "." + source.get("methodName") + " · "
                    + (source.get("fileName") == null ? "文件未记录" : source.get("fileName")) + ":" + source.get("lineNumber");
            if (shown.add(location)) out.append("- ").append(InvestigationPrivacy.markdown(location))
                    .append("（证据置信度 ").append(source.get("confidence")).append("）\n");
            if (shown.size() >= 30) { out.append("- 更多位置请在 Console 中查看。\n"); break; }
        }
        if (shown.isEmpty()) out.append("当前没有可展示的业务源码锚点。检查调用包配置与源码版本后重新执行。\n");
    }
    @SuppressWarnings("unchecked")
    private void appendDivergence(StringBuilder out, String label, Object value) {
        if (!(value instanceof Map)) { out.append("- ").append(label).append("：该侧路线已结束。\n"); return; }
        Map<String, Object> step = (Map<String, Object>) value;
        out.append("- ").append(label).append("：").append(InvestigationPrivacy.markdown(step.get("type")))
                .append(" / ").append(InvestigationPrivacy.markdown(step.get("operation")));
        Object source = step.get("source");
        if (source instanceof Map) out.append(" · ").append(InvestigationPrivacy.markdown(((Map<?, ?>) source).get("className")))
                .append('.').append(InvestigationPrivacy.markdown(((Map<?, ?>) source).get("methodName")));
        out.append('\n');
    }
    private String label(Object value) {
        return value == null || String.valueOf(value).trim().isEmpty() || "default".equals(value) ? "未确认" : InvestigationPrivacy.markdown(value);
    }
    private String join(List<String> values) {
        if (values == null || values.isEmpty()) return "无";
        List<String> safe = new ArrayList<>(); for (String value : values) safe.add(InvestigationPrivacy.markdown(value));
        return String.join("、", safe);
    }
    private String escapeRoute(String route) {
        return route.replace("|", "\\|").replace("`", "'").replace("<", "&lt;").replace(">", "&gt;");
    }
}
