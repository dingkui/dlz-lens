package com.dlz.lens.admin.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 双库存储对：只管理全新的主库（元数据/故事）与明细库（事件/回执），禁止把旧单文件 Lens 数据库作为其中一侧使用；负责准备、初始化、身份校验与成对关闭。
 */
final class LensStorePair implements AutoCloseable {
    static final String MAIN = "lens-main-v3.db";
    static final String EVENTS = "lens-events-v3.db";
    private final LensSqliteStore main;
    private final LensSqliteStore detail;
    final LensMetadataStore metadata;
    final LensEventStore events;

    LensStorePair(Path directory) throws IOException {
        this(directory.resolve(MAIN),directory.resolve(EVENTS),2);
    }

    LensStorePair(Path a, Path b,int readers) throws IOException {
        prepare(a,b);
        main = new LensSqliteStore(a);
        try {
            detail = new LensSqliteStore(b,readers);
            try {
                if (!identity(main,"main").equals(identity(detail,"events")))
                    throw new IllegalStateException("Mismatched Lens database pair");
                metadata = new LensMetadataStore(main);
                events = new LensEventStore(detail);
            } catch (RuntimeException e) {
                detail.close();
                throw e;
            }
        } catch (RuntimeException e) {
            main.close();
            throw e;
        }
    }

    static void prepare(Path a,Path b) throws IOException {
        Files.createDirectories(a.toAbsolutePath().getParent());
        Files.createDirectories(b.toAbsolutePath().getParent());
        if(a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize()))
            throw new IOException("Identical Lens database paths");
        boolean fresh = Files.notExists(a, LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(b, LinkOption.NOFOLLOW_LINKS);
        if (fresh) {
            // CREATE_NEW prevents another initializer from replacing a concurrently created file.
            for (String suffix : new String[]{"-wal","-shm","-journal"}) {
                if (Files.exists(Path.of(a+suffix)) || Files.exists(Path.of(b+suffix)))
                    throw new IOException("Orphan SQLite sidecar in Lens directory");
            }
            Files.createFile(a);
            Files.createFile(b);
            String pair=UUID.randomUUID().toString();
            initialize(a,pair,"main");
            initialize(b,pair,"events");
        } else if (!Files.isRegularFile(a,LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(b,LinkOption.NOFOLLOW_LINKS) || Files.isSameFile(a,b)) {
            throw new IOException("Missing or invalid Lens database pair");
        }

    }

    private static void initialize(Path file,String pair,String role) throws IOException {
        try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+file.toAbsolutePath().toUri());
            var sql=connection.createStatement()){
            sql.execute("create table lens_store_state(pair_id text primary key,role text,version integer)");
            try(var stmt=connection.prepareStatement("insert into lens_store_state values(?,?,3)")){
                stmt.setString(1,pair);
                stmt.setString(2,role);
                stmt.executeUpdate();
            }
        } catch(java.sql.SQLException ex){throw new IOException("Cannot initialize Lens database pair",ex);}
    }

    private static String identity(LensSqliteStore db, String role) {
        var ids = db.read(j -> j.queryForList(
                "select pair_id from lens_store_state where role=? and version=3", String.class,role));
        if (ids.size()!=1) throw new IllegalStateException("Expected a v3 Lens "+role+" database. Configure a fresh database pair.");
        return ids.get(0);
    }

    @Override
    public void close() {
        try {
            detail.close();
        } finally {
            main.close();
        }
    }
}
