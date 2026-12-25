package com.dlz.lens.admin.analysis;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.CallerInfo;
import com.dlz.lens.protocol.model.SourceAnchorSet;
import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 发现证据引用：指向具体事件（ID、操作、事务、开始时间、耗时、调用方与来源锚点），用于从 Finding 回溯到原始证据；不会复制进规范类型身份。
 */
@Getter
public class StoryFindingEvidence implements Serializable {
    private static final long serialVersionUID = 1L;
    @Setter private String eventId;
    @Setter private String operation;
    @Setter private String transactionId;
    @Setter private long startedAt;
    @Setter private long durationMs;
    @Setter private CallerInfo caller;
    private SourceAnchorSet sourceAnchors = SourceAnchorSet.empty();
    static StoryFindingEvidence from(SqlRecord record) {
        StoryFindingEvidence evidence = new StoryFindingEvidence(); evidence.eventId = record.getId(); evidence.operation = record.getOperationType();
        evidence.transactionId = record.getTransactionId(); evidence.startedAt = record.getTimestamp(); evidence.durationMs = Math.max(0, record.getCostMs());
        evidence.caller = record.getCaller(); evidence.sourceAnchors = record.getSourceAnchors(); return evidence;
    }
    public void setSourceAnchors(SourceAnchorSet value) { sourceAnchors = value == null ? SourceAnchorSet.empty() : value; }
}
