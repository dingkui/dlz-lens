package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.RequestTrace;
import com.dlz.lens.protocol.model.BuildIdentity;
import lombok.Getter;
import lombok.Setter;

/**
 * 可移植证据快照：包含 schema 版本、保存 ID、标题、保存时间、构建身份与请求实例（RequestTrace），独立于最近请求环形缓冲，可导出/导入用于离线排查。
 */
@Getter
@Setter
public class SavedStory {
    private int schemaVersion = 1;
    private String savedId;
    private String title;
    private long savedAt;
    private BuildIdentity build;
    private RequestTrace instance;
}
