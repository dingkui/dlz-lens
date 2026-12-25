package com.dlz.lens.admin.analysis;

import java.util.Collections;
import java.util.Map;

/**
 * Admin 目录持久化扩展接口：与 Admin DataSource 共享，不包含采集运行时。实现负责快照加载/保存、维护与诊断。
 */
public interface StoryStore extends AutoCloseable {
    StoryCatalogSnapshot load() throws Exception;
    void save(StoryCatalogSnapshot snapshot) throws Exception;
    default Map<String, Object> diagnostics() { return Collections.emptyMap(); }
    @Override void close() throws Exception;
}
