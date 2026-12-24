package com.dlz.lens.admin.model;

import lombok.Getter;
import lombok.Setter;
import com.dlz.lens.protocol.model.EventRecord;
import java.util.*;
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
