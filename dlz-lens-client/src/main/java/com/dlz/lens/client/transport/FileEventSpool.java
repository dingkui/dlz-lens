package com.dlz.lens.client.transport;

import com.dlz.lens.protocol.transport.EventBatch;

import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 小型 append-safe 磁盘批次缓冲（普通模式 spool）：把 {@link EventBatch} 以 Java 序列化形式写入单个分段文件，作为投递缓冲而不是本地 Story Catalog。
 *
 * <p>实现要点：</p>
 * <ul>
 * <li>写入采用“临时文件 + 原子改名”生成 {@code .pending} 文件，避免半写文件被读到；</li>
 * <li>按总字节上限控制容量，写入前检查；超出返回 false 由上层计入丢弃；</li>
 * <li>按文件名（时间戳+批次序号）排序取出最旧批次重发，确认后删除文件；</li>
 * <li>所有读写异常被捕获降级，不让传输线程崩溃。</li>
 * </ul>
 */
final class FileEventSpool {
    private final Path directory;
    private final long maxBytes;

    FileEventSpool(Path directory, long maxBytes) throws Exception {
        this.directory = directory;
        this.maxBytes = Math.max(0, maxBytes);
        Files.createDirectories(directory);
    }

    synchronized boolean write(EventBatch batch) {
        try {
            byte[] data = serialize(batch);
            if (data.length > maxBytes || size() > maxBytes - data.length) return false;
            String name = String.format("%019d-%019d-%s.pending", System.currentTimeMillis(), batch.getBatchSequence(),
                java.util.UUID.nameUUIDFromBytes(String.valueOf(batch.getBootId()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            Path target = directory.resolve(name);
            Path temp = directory.resolve(name + ".tmp");
            Files.write(temp, data);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    synchronized StoredBatch oldest() {
        try (Stream<Path> files = Files.list(directory)) {
            Optional<Path> file = files.filter(path -> path.getFileName().toString().endsWith(".pending"))
                    .min(Comparator.comparing(path -> path.getFileName().toString()));
            if (!file.isPresent()) return null;
            try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(file.get()))) {
                return new StoredBatch(file.get(), (EventBatch) input.readObject());
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    synchronized void acknowledge(StoredBatch batch) {
        try { Files.deleteIfExists(batch.path); } catch (Exception ignored) { }
    }

    private long size() throws Exception {
        try (Stream<Path> files = Files.list(directory)) {
            long total = 0;
            for (Path path : (Iterable<Path>) files::iterator) total += Files.size(path);
            return total;
        }
    }

    private byte[] serialize(EventBatch batch) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) { output.writeObject(batch); }
        return bytes.toByteArray();
    }

    static final class StoredBatch {
        private final Path path;
        private final EventBatch batch;
        private StoredBatch(Path path, EventBatch batch) { this.path = path; this.batch = batch; }
        EventBatch getBatch() { return batch; }
    }
}
