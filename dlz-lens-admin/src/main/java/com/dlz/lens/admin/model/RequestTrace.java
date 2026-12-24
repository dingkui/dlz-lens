package com.dlz.lens.admin.model;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.TriggerType;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.ExceptionDetail;
import com.dlz.lens.admin.model.StoryCompleteness;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 请求级追踪聚合 - 一个请求的所有 IO 操作
 * 用于"请求故事回放"
 */
public class RequestTrace implements Serializable {
    @Getter @Setter private String observedFamilyId;
    @Getter @Setter private String observedTypeId;
    @Getter @Setter private String instanceId;
    private static final long serialVersionUID = 1L;

    @Getter @Setter private String traceId;
    @Getter @Setter private String storyInstanceId;
    @Getter @Setter private String distributedTraceId;
    @Getter @Setter private String segmentId;
    @Getter @Setter private String appName;
    @Getter @Setter private String buildId;
    @Getter @Setter private String buildVersion;
    @Getter @Setter private String buildEnvironment;
    @Getter @Setter private volatile boolean evidenceFinalized;
    @Getter @Setter private String scenario;
    @Getter @Setter private String inputLabel;
    @Getter @Setter private String environmentLabel;
    @Getter @Setter private String requestUrl;
    @Getter @Setter private String requestMethod;
    @Setter private TriggerType triggerType;

    public TriggerType getTriggerType() { return triggerType == null ? TriggerType.HTTP : triggerType; }

    @Getter @Setter private String routeTemplate;
    @Getter @Setter private String entryClassName;
    @Getter @Setter private String entryMethodName;
    @Getter @Setter private long startTime;
    @Getter @Setter private long endTime;
    @Getter @Setter private long totalCostMs;
    @Getter @Setter private int sqlCount;
    @Getter @Setter private int slowSqlCount;
    @Getter @Setter private int errorCount;
    @Getter @Setter private boolean hasSlowSql;
    @Getter @Setter private boolean hasError;
    @Getter @Setter private boolean hasNPlusOne;
    @Getter @Setter private boolean hasTxHttpRisk;
    @Getter @Setter private boolean hasLargeTx;
    @Getter @Setter private int httpStatus;
    @Getter @Setter private boolean completed;
    @Getter @Setter private StoryCompleteness completeness = StoryCompleteness.OPEN;
    @Getter @Setter private int droppedEventCount;
    @Getter @Setter private String requestErrorType;
    @Getter @Setter private String requestErrorMessage;
    @Getter @Setter private List<ExceptionDetail> requestExceptionDetails;
    @Getter @Setter private boolean requestExceptionTruncated;

    /** 该请求涉及的所有 IO 记录（按 seqInTrace 排序） */
    private List<SqlRecord> records = new ArrayList<>();

    public RequestTrace() {
    }

    public RequestTrace(String traceId) {
        this.traceId = traceId;
        this.storyInstanceId = traceId;
    }

    /**
     * 添加一条记录到 trace，自动更新统计字段
     */
    public synchronized void addRecord(SqlRecord record) {
        records.add(record);
        // 不同入站线程可能复用同一 traceId，但各自的本地序号都从 1 开始。
        // 以事件开始时间 + 存储全局序号稳定排序，再生成故事内唯一连续序号。
        records.sort(Comparator.comparingLong(SqlRecord::getTimestamp)
                .thenComparingLong(SqlRecord::getSeq));
        for (int i = 0; i < records.size(); i++) {
            records.get(i).setSeqInTrace(i + 1);
        }

        countEvent(record);
    }

    // Older journals may have appended the same late event multiple times.
    public synchronized void repairDuplicateEvents() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        if (!records.removeIf(r -> r.getId() != null && !ids.add(r.getId()))) return;
        sqlCount = slowSqlCount = errorCount = 0;
        hasSlowSql = hasNPlusOne = hasTxHttpRisk = hasLargeTx = false;
        hasError = requestErrorType != null || httpStatus >= 400;
        int seq = 0;
        for (SqlRecord record : records) {
            record.setSeqInTrace(++seq);
            countEvent(record);
        }
    }

    public synchronized boolean containsEvent(String id) {
        return id != null && records.stream().anyMatch(r -> id.equals(r.getId()));
    }

    private void countEvent(SqlRecord record) {
        // 更新统计
        if (record.getType() != null) {
            if (record.getType().isSql()) {
                sqlCount++;
            }
        } else if (record.getOperationType() != null) {
            // 无 type 时根据 operationType 判断
            String op = record.getOperationType().toUpperCase();
            if (op.startsWith("SELECT") || op.startsWith("INSERT") || op.startsWith("UPDATE")
                    || op.startsWith("DELETE") || op.startsWith("BEGIN") || op.startsWith("COMMIT")
                    || op.startsWith("ROLLBACK")) {
                sqlCount++;
            }
        }

        if (record.isSlowSql() && record.getType() != com.dlz.lens.protocol.model.ExecuteType.METHOD) {
            slowSqlCount++;
            hasSlowSql = true;
        }
        if (!record.isSuccess()) {
            errorCount++;
            hasError = true;
        }
        if (record.isNPlusOneSuspected()) {
            hasNPlusOne = true;
        }
        if (record.getTags() != null) {
            if (record.getTags().contains("TX_HTTP_RISK")) {
                hasTxHttpRisk = true;
            }
            if (record.getTags().contains("TX_LARGE")) {
                hasLargeTx = true;
            }
        }

        // 更新时间范围
        if (record.getTimestamp() > 0) {
            if (startTime == 0 || record.getTimestamp() < startTime) {
                startTime = record.getTimestamp();
            }
            if (!completed) {
                endTime = Math.max(endTime, record.getTimestamp());
                totalCostMs = Math.max(0, endTime - startTime);
            }
        }
    }

    /**
     * 标记 trace 完成，计算总耗时
     */
    public synchronized void finish() {
        long now = System.currentTimeMillis();
        complete(now, startTime > 0 ? now - startTime : 0,
                httpStatus, requestErrorType, requestErrorMessage);
    }

    public synchronized void complete(long endTime, long totalCostMs, int httpStatus,
                                      String errorType, String errorMessage) {
        this.endTime = endTime;
        this.totalCostMs = Math.max(0, totalCostMs);
        this.httpStatus = httpStatus;
        this.completed = true;
        this.evidenceFinalized = false;
        this.completeness = droppedEventCount > 0 ? StoryCompleteness.PARTIAL : StoryCompleteness.COMPLETE;
        this.requestErrorType = errorType;
        this.requestErrorMessage = errorMessage;
        if (errorType != null || httpStatus >= 400) {
            this.hasError = true;
        }
    }

    public synchronized void markDroppedEvent() {
        markDroppedEvents(1);
    }

    public synchronized void markDroppedEvents(int count) {
        if (count <= 0) return;
        droppedEventCount = (int) Math.min(Integer.MAX_VALUE, (long) droppedEventCount + count);
        completeness = StoryCompleteness.PARTIAL;
    }

    public synchronized void markTimedOut() {
        this.completed = true;
        this.completeness = StoryCompleteness.TIMED_OUT;
    }

    public boolean isBaselineEligible() {
        return completed && completeness == StoryCompleteness.COMPLETE;
    }

    // Getters & Setters
    @Getter @Setter private String catalogPathId;
    @Getter @Setter private String gitCommit;

    public synchronized List<SqlRecord> getRecords() { return new ArrayList<>(records); }
    public synchronized void setRecords(List<SqlRecord> records) {
        this.records = records == null ? new ArrayList<>() : new ArrayList<>(records);
        if (this.records.contains(null)) throw new IllegalArgumentException("Story records cannot contain null events");
        if (!this.records.isEmpty()) {
            this.records.sort(Comparator.comparingLong(SqlRecord::getTimestamp)
                    .thenComparingLong(SqlRecord::getSeq));
            for (int i = 0; i < this.records.size(); i++) {
                this.records.get(i).setSeqInTrace(i + 1);
            }
        }
    }
}
