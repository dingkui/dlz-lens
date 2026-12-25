package com.dlz.lens.admin.persistence;

import com.dlz.db.DB;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Admin 文档持久化：基于 DLZ-DB 适配器与 Spring 事务的统一文档存储（lens_console_document），支持 SQLite/MySQL/H2 等方言识别与校验、schema 版本管理、超过 64 MiB 的文档拒绝、按 namespace 键的 put/get/list/delete/clear/retain 与诊断。
 *
 * <p>可选持有 {@link SplitJournal}：开启双库模式时承载明细日志与投影能力。</p>
 */
public final class EvidenceDatabase implements AutoCloseable {
    public static final String DOCUMENT_TABLE = "lens_console_document";
    public static final int SCHEMA_VERSION = 1;
    public static final int MAX_JSON_BYTES = 64 * 1024 * 1024;
    private static final long DAY_MS = 86_400_000L;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String dialect;
    private final SplitJournal split;
    public SplitJournal split() { return split; }
    private boolean closed;

    public EvidenceDatabase(DataSource dataSource, String dialect) {
        this(dataSource,dialect,null);
    }

    EvidenceDatabase(DataSource dataSource,String dialect,SplitJournal split) {
        this.split=split;
        if (dataSource == null) throw new IllegalArgumentException("Admin DataSource is required");
        DatabaseIdentity identity;
        try {
            identity = identify(dataSource);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot inspect Admin database", e);
        }
        String requested = normalizeDialect(dialect);
        if (requested != null && !requested.equals(identity.dialect))
            throw new IllegalArgumentException("Database dialect mismatch");
        this.dialect = requested == null ? identity.dialect : requested;
        initialize();
    }

    private void initialize() {
        execute(documentDdl(dialect));
        execute(
                "CREATE TABLE IF NOT EXISTS lens_console_meta (meta_key VARCHAR(64) PRIMARY KEY,"
                    + " meta_value VARCHAR(128) NOT NULL)");
        if (!"mysql".equals(dialect))
            execute(
                    "CREATE INDEX IF NOT EXISTS idx_lens_document_updated ON lens_console_document"
                        + " (namespace, updated_at)");
        List<String> versions =
                strings(
                        "SELECT meta_value FROM lens_console_meta WHERE meta_key = ?",
                        "schema_version");
        if (!versions.isEmpty() && !String.valueOf(SCHEMA_VERSION).equals(versions.get(0)))
            throw new IllegalStateException(
                    "Unsupported Lens Console database schema version: " + versions.get(0));
        if (versions.isEmpty())
            execute(
                    "INSERT INTO lens_console_meta (meta_key, meta_value) VALUES (?, ?)",
                    "schema_version",
                    String.valueOf(SCHEMA_VERSION));
    }

    public synchronized void put(String namespace, String id, String json, long updatedAt) {
        validateNamespace(namespace);
        validateId(id);
        validateJson(json);
        if (updatedAt < 0) throw new IllegalArgumentException("updatedAt must not be negative");
        inDatabase(
                () ->
                        transaction(
                                () -> {
                                    if ("mysql".equals(dialect))
                                        execute(
                                                upsertSql(dialect),
                                                namespace,
                                                id,
                                                json,
                                                updatedAt,
                                                json,
                                                updatedAt);
                                    else
                                        execute(upsertSql(dialect), namespace, id, json, updatedAt);
                                    return null;
                                }));
    }

    public synchronized boolean acceptBatch(String key, String json, long observedAt) {
        return acceptBatch(key,json,observedAt,java.util.Collections.emptyMap());
    }

    public synchronized void initializeDictionary() {
        execute("CREATE TABLE IF NOT EXISTS lens_dict_ref (batch_id VARCHAR(64) NOT NULL,"
                + " dict_id VARCHAR(64) NOT NULL, PRIMARY KEY(batch_id,dict_id))");
    }

    public synchronized void pruneDictionary() {
        transaction(() -> {
            execute("DELETE FROM lens_dict_ref WHERE NOT EXISTS (SELECT 1 FROM lens_console_document d"
                    + " WHERE d.namespace='ingest-batches' AND d.document_id=lens_dict_ref.batch_id)");
            execute("DELETE FROM lens_console_document WHERE namespace='ingest-dict' AND document_id NOT IN"
                    + " (SELECT dict_id FROM lens_dict_ref)");
            return null;
        });
    }

    public synchronized boolean acceptBatch(String key, String json, long observedAt,
                                             java.util.Map<String,String> dictionary) {
        try {
            return transaction(
                    () -> {
                        String fingerprint = fingerprint(json);
                        String accepted = get("ingest-receipts", key);
                        if (accepted != null) {
                            if (!accepted.equals(fingerprint))
                                throw new IllegalArgumentException(
                                        "Batch identity reused with different content");
                            return false;
                        }
                        for (var entry:dictionary.entrySet()) {
                            String existing=get("ingest-dict",entry.getKey());
                            if(existing==null)put("ingest-dict",entry.getKey(),entry.getValue(),observedAt);
                            else if(!existing.equals(entry.getValue()))
                                throw new IllegalArgumentException("Dictionary digest collision");
                            execute("INSERT INTO lens_dict_ref(batch_id,dict_id) VALUES (?,?)",key,entry.getKey());
                        }
                        put("ingest-batches", key, json, observedAt);
                        put("ingest-receipts", key, fingerprint, observedAt);
                        return true;
                    });
        } catch (RuntimeException failure) {
            Throwable cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            if (cause instanceof IllegalArgumentException) throw (IllegalArgumentException) cause;
            throw failure;
        }
    }

    private static String fingerprint(String json) {
        try {
            byte[] hash =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(json.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("\"");
            for (byte item : hash) result.append(String.format("%02x", item));
            return result.append('"').toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public synchronized String get(String namespace, String id) {
        validateNamespace(namespace);
        validateId(id);
        return inDatabase(
                () -> {
                    List<String> values =
                            strings(
                                    "SELECT payload FROM lens_console_document WHERE namespace = ?"
                                        + " AND document_id = ?",
                                    namespace,
                                    id);
                    return values.isEmpty() ? null : values.get(0);
                });
    }

    /** Preserve receipt fingerprints and original retention timestamps. */
    public synchronized void replaceJournalPayload(String key, String payload) {
        if (payload==null) delete("ingest-batches",key);
        else execute("update lens_console_document set payload=? where namespace='ingest-batches' and document_id=?",payload,key);
    }

    public synchronized List<String> journalKeys(int limit) {
        if (limit < 1 || limit > 100000) throw new IllegalArgumentException("Invalid journal limit");
        return strings("SELECT document_id FROM lens_console_document WHERE namespace = ?"
                + " ORDER BY updated_at DESC, document_id DESC LIMIT ?", "ingest-batches",limit);
    }

    public synchronized List<Document> list(String namespace, int limit) {
        validateNamespace(namespace);
        if (limit < 0 || limit > 100000) throw new IllegalArgumentException("Invalid limit");
        if(split!=null) return split.main.read(j->j.query(
                "select document_id,payload,updated_at from lens_console_document where namespace=? order by updated_at desc,document_id asc limit ?",
                (rs,n)->new Document(rs.getString(1),rs.getString(2),rs.getLong(3)),namespace,limit));
        List<Document> result = new java.util.ArrayList<>();
        for (com.dlz.db.model.ResultMap row :
                DB.jdbc.list(
                        "SELECT document_id AS id, payload, updated_at AS stamp FROM"
                            + " lens_console_document WHERE namespace = ? ORDER BY updated_at DESC,"
                            + " document_id ASC LIMIT ?",
                        namespace,
                        limit))
            result.add(
                    new Document(
                            String.valueOf((Object) row.get("id")),
                            String.valueOf((Object) row.get("payload")),
                            ((Number) row.get("stamp")).longValue()));
        return result;
    }

    public synchronized boolean delete(String namespace, String id) {
        validateNamespace(namespace);
        validateId(id);
        return inDatabase(
                () ->
                        execute(
                                        "DELETE FROM lens_console_document WHERE namespace = ? AND"
                                            + " document_id = ?",
                                        namespace,
                                        id)
                                > 0);
    }

    public synchronized void clear(String namespace) {
        validateNamespace(namespace);
        inDatabase(
                () -> execute("DELETE FROM lens_console_document WHERE namespace = ?", namespace));
    }

    /** Zero retentionDays disables age pruning; zero maxEntries clears this namespace. */
    public synchronized void retain(String namespace, int maxEntries, int retentionDays) {
        validateNamespace(namespace);
        if (maxEntries < 0 || retentionDays < 0)
            throw new IllegalArgumentException("retention values must not be negative");
        inDatabase(
                () ->
                        transaction(
                                () -> {
                                    if (retentionDays > 0) {
                                        long cutoff =
                                                System.currentTimeMillis() - retentionDays * DAY_MS;
                                        execute(
                                                "DELETE FROM lens_console_document WHERE namespace"
                                                    + " = ? AND updated_at < ?",
                                                namespace,
                                                cutoff);
                                    }
                                    List<String> excess;
                                    do {
                                        excess =
                                                strings(
                                                        "SELECT document_id FROM"
                                                            + " lens_console_document WHERE"
                                                            + " namespace = ? ORDER BY updated_at"
                                                            + " DESC, document_id ASC LIMIT ?"
                                                            + " OFFSET ?",
                                                        namespace,
                                                        500,
                                                        maxEntries);
                                        for (String id : excess)
                                            execute(
                                                    "DELETE FROM lens_console_document WHERE"
                                                        + " namespace = ? AND document_id = ?",
                                                    namespace,
                                                    id);
                                    } while (!excess.isEmpty());
                                    return null;
                                }));
    }

    public synchronized Map<String, Object> diagnostics() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("storage", "dlz-db");
        result.put("dialect", dialect);
        result.put("schemaVersion", SCHEMA_VERSION);
        result.put("table", DOCUMENT_TABLE);
        result.put("closed", closed);
        if (!closed)
            result.put(
                    "documents",
                    inDatabase(
                            () ->
                                    Long.parseLong(
                                            strings("SELECT COUNT(*) FROM lens_console_document")
                                                    .get(0))));
        return result;
    }

    private <T> T inDatabase(Supplier<T> action) {
        if (closed) throw new IllegalStateException("Admin database closed");
        return action.get();
    }

    private int execute(String sql, Object... parameters) {
        if(split!=null) return split.main.read(j->j.update(sql,parameters));
        return DB.jdbc.execute(sql, parameters);
    }

    private List<String> strings(String sql, Object... parameters) {
        List<String> result = new java.util.ArrayList<>();
        if(split!=null) return split.main.read(j->j.query(sql,(rs,n)->rs.getString(1),parameters));
        for (com.dlz.db.model.ResultMap row : DB.jdbc.list(sql, parameters))
            result.add(String.valueOf(row.values().iterator().next()));
        return result;
    }

    public <T> T transaction(Supplier<T> action) {
        if(split!=null) return split.main.write(j->action.get());
        return DB.tx.run(action);
    }

    private static DatabaseIdentity identify(DataSource source) throws SQLException {
        try (Connection connection = source.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            String url = meta.getURL(), product = meta.getDatabaseProductName();
            String productName = String.valueOf(product).toLowerCase(Locale.ROOT);
            String jdbcUrl = String.valueOf(url).toLowerCase(Locale.ROOT);
            String detected;
            if (productName.contains("sqlite") || jdbcUrl.startsWith("jdbc:sqlite:"))
                detected = "sqlite";
            else if ("h2".equals(productName) || jdbcUrl.startsWith("jdbc:h2:")) detected = "h2";
            else if (productName.contains("postgresql") || jdbcUrl.startsWith("jdbc:postgresql:"))
                detected = "postgresql";
            else if (productName.contains("mysql")
                    || productName.contains("mariadb")
                    || jdbcUrl.startsWith("jdbc:mysql:")
                    || jdbcUrl.startsWith("jdbc:mariadb:")) detected = "mysql";
            else
                throw new IllegalArgumentException(
                        "Unsupported Lens Console JDBC database product: " + product);
            return new DatabaseIdentity(detected, url, product);
        }
    }

    static String normalizeDialect(String value) {
        if (value == null || value.trim().isEmpty() || "auto".equalsIgnoreCase(value.trim()))
            return null;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if ("sqlite3".equals(normalized)) normalized = "sqlite";
        if ("mariadb".equals(normalized)) normalized = "mysql";
        if ("postgres".equals(normalized)) normalized = "postgresql";
        if (!"sqlite".equals(normalized)
                && !"h2".equals(normalized)
                && !"mysql".equals(normalized)
                && !"postgresql".equals(normalized))
            throw new IllegalArgumentException(
                    "Unsupported Lens Console database dialect: " + value);
        return normalized;
    }

    static String documentDdl(String dialect) {
        if ("mysql".equals(dialect))
            return "CREATE TABLE IF NOT EXISTS lens_console_document (namespace VARCHAR(64)"
                       + " CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL, document_id"
                       + " VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL, payload"
                       + " LONGTEXT NOT NULL, updated_at BIGINT NOT NULL, PRIMARY KEY (namespace,"
                       + " document_id), KEY idx_lens_document_updated (namespace, updated_at))"
                       + " ENGINE=InnoDB";
        String payloadType = "h2".equals(dialect) ? "CLOB" : "TEXT";
        return "CREATE TABLE IF NOT EXISTS lens_console_document (namespace VARCHAR(64) NOT NULL,"
                   + " document_id VARCHAR(128) NOT NULL, payload "
                + payloadType
                + " NOT NULL, updated_at BIGINT NOT NULL, PRIMARY KEY (namespace, document_id))";
    }

    static String upsertSql(String dialect) {
        String insert =
                "INSERT INTO lens_console_document (namespace, document_id, payload, updated_at)"
                    + " VALUES (?, ?, ?, ?)";
        if ("mysql".equals(dialect))
            return insert + " ON DUPLICATE KEY UPDATE payload = ?, updated_at = ?";
        if ("h2".equals(dialect))
            return "MERGE INTO lens_console_document (namespace, document_id, payload, updated_at)"
                       + " KEY (namespace, document_id) VALUES (?, ?, ?, ?)";
        return insert
                + " ON CONFLICT (namespace, document_id) DO UPDATE SET payload = excluded.payload,"
                + " updated_at = excluded.updated_at";
    }

    private static void validateNamespace(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}"))
            throw new IllegalArgumentException(
                    "Invalid Console document namespace (max 64 characters)");
    }

    private static void validateId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.:@/-]{0,127}"))
            throw new IllegalArgumentException("Invalid Console document id (max 128 characters)");
    }

    private static void validateJson(String value) {
        if (value == null
                || value.length() > MAX_JSON_BYTES
                || value.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES)
            throw new IllegalArgumentException("Console document JSON exceeds the 64 MiB limit");
        try {
            com.fasterxml.jackson.core.JsonParser parser = JSON.getFactory().createParser(value);
            try {
                if (JSON.readTree(parser) == null || parser.nextToken() != null)
                    throw new IllegalArgumentException(
                            "Console document must contain one JSON value");
            } finally {
                parser.close();
            }
        } catch (java.io.IOException failure) {
            throw new IllegalArgumentException("Invalid Console document JSON", failure);
        }
    }

    @Override
    public synchronized void close() {
        if(!closed && split!=null) split.close();
        closed = true;
    }

    public static final class Document {
        @Getter private final String id;
        @Getter private final String json;
        @Getter private final long updatedAt;

        public Document(String id, String json, long updatedAt) {
            this.id = id;
            this.json = json;
            this.updatedAt = updatedAt;
        }

    }

    private static final class DatabaseIdentity {
        final String dialect, url, product;

        DatabaseIdentity(String dialect, String url, String product) {
            this.dialect = dialect;
            this.url = url;
            this.product = product;
        }
    }
}
