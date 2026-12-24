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

/** Small append-safe batch spool. It is a delivery buffer, never a local Story Catalog. */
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
