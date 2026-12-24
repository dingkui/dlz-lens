package com.dlz.lens.admin.analysis;

import java.util.Collections;
import java.util.Map;

/** Admin catalog persistence; shares the Admin DataSource and has no capture runtime. */
public interface StoryStore extends AutoCloseable {
    StoryCatalogSnapshot load() throws Exception;
    void save(StoryCatalogSnapshot snapshot) throws Exception;
    default Map<String, Object> diagnostics() { return Collections.emptyMap(); }
    @Override void close() throws Exception;
}
