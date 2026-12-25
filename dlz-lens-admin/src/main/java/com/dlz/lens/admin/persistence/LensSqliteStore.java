package com.dlz.lens.admin.persistence;

import com.dlz.db.DB;
import com.dlz.db.core.ds.DataSourceProperty;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;

/**
 * Admin 私有 SQLite 存储绑定：使用独立的命名 dlz-db 绑定（不改变进程默认绑定），封装连接、写入事务、关闭等操作。
 */
final class LensSqliteStore implements AutoCloseable {
    private final String name = "lens-" + UUID.randomUUID();
    private final JdbcTemplate jdbc;

    LensSqliteStore(Path file) { this(file,2); }
    LensSqliteStore(Path file,int readers) {
        var props = new DataSourceProperty();
        props.setName(name);
        props.setDriverClassName("org.sqlite.JDBC");
        props.setUrl("jdbc:sqlite:" + file.toAbsolutePath().normalize().toUri()
                + "?journal_mode=WAL&synchronous=FULL&busy_timeout=1500&foreign_keys=on");
        props.setMaxPoolSize(readers+1);
        props.setMinIdle(1);
        DB.ds.setDataSource(props);
        try {
            jdbc = DB.ds.use(name, () -> new JdbcTemplate(DB.ds.getDataSource()));
            if (!"wal".equalsIgnoreCase(jdbc.queryForObject("PRAGMA journal_mode", String.class)))
                throw new IllegalStateException("SQLite WAL unavailable");
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    <T> T write(Function<JdbcTemplate, T> action) {
        return DB.tx.run(name, () -> action.apply(jdbc));
    }

    <T> T read(Function<JdbcTemplate, T> action) {
        return DB.ds.use(name, () -> action.apply(jdbc));
    }

    @Override
    public void close() {
        DB.ds.removeDataSource(name);
    }
}
