package com.dlz.lens.admin.model;

import com.dlz.lens.protocol.model.EventRecord;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询视图记录：继承协议 {@link EventRecord}，增加 Admin 派生字段（instanceId、buildId、seq、formattedSql、slowSql、nPlusOneSuspected、issues）。
 *
 * <p>{@code caseSql} 为控制台时间线和现场 SQL 导出专用且标记 JsonIgnore/transient，不参与普通 REST、WebSocket、快照与 MCP 序列化。</p>
 */
@Getter
@Setter
public class SqlRecord extends EventRecord {
    private String instanceId;
    // Excluded from ordinary REST, WebSocket, snapshots and MCP serialization.
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Getter(lombok.AccessLevel.NONE)
    @Setter(lombok.AccessLevel.NONE)
    public transient com.dlz.lens.admin.workspace.CaseSql caseSql;
    private String buildId;
    private long seq;
    private String formattedSql;
    private boolean slowSql;
    private boolean nPlusOneSuspected;
    private List<String> issues;
    public boolean isSlow() { return slowSql; }
    public void setSlow(boolean slow) { this.slowSql = slow; }
    public void addIssue(String issue) {
        if (issues == null) issues = new ArrayList<>();
        issues.add(issue);
    }
}
