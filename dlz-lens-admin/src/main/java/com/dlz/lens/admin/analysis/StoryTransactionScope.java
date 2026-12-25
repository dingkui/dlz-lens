package com.dlz.lens.admin.analysis;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 观测到的事务边界：记录事务 ID、开始/结束时间、是否观测到 BEGIN/COMMIT、涉及事件 ID 列表及是否截断。
 *
 * <p>显式区分“缺失 BEGIN/COMMIT 证据”与真实未提交，避免对不完整证据做错误判断。</p>
 */
@Getter
@Setter
public class StoryTransactionScope implements Serializable {
    private static final long serialVersionUID = 1L;
    private String transactionId;
    private long startedAt;
    private long endedAt;
    private boolean beginObserved;
    private boolean completionObserved;
    private List<String> eventIds = new ArrayList<>();
    private boolean eventIdsTruncated;
}
