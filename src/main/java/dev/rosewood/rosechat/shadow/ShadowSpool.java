package dev.rosewood.rosechat.shadow;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Single-owner, bounded disk queue. Only a verified durable receipt permits removal. */
final class ShadowSpool implements AutoCloseable {
    static final int MAX_ROW = 8192;
    private static final String ROW_PATTERN = "[0-9]{13}-[0-9a-f-]{36}\\.json";
    private final Path directory;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private final int capacity;
    private final long retentionMillis;
    private volatile int count;

    ShadowSpool(Path directory, String binding, int capacity, long retentionMillis) throws IOException {
        if (capacity < 1 || capacity > 10000 || retentionMillis < 1) {
            throw new IllegalArgumentException("Invalid shadow spool limits");
        }
        this.directory = directory;
        this.capacity = capacity;
        this.retentionMillis = retentionMillis;
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid shadow spool directory");
        }
        lockChannel = FileChannel.open(directory.resolve("owner.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) {
                throw new IOException("Shadow spool already owned");
            }
            verifyBinding(binding);
            count = entries().size();
        } catch (IOException | RuntimeException exception) {
            lockChannel.close();
            throw exception;
        }
    }

    private void verifyBinding(String binding) throws IOException {
        Path file = directory.resolve("binding");
        byte[] expected = binding.getBytes(StandardCharsets.US_ASCII);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            // Never silently adopt existing rows under a different destination.
            if (!entries().isEmpty()) {
                throw new IOException("Missing shadow spool binding");
            }
            forcedWrite(file, expected);
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) != expected.length
                || !java.security.MessageDigest.isEqual(Files.readAllBytes(file), expected)) {
            throw new IOException("Shadow spool binding mismatch");
        }
    }

    List<Path> entries() throws IOException {
        List<Path> result = new ArrayList<>();
        try (var paths = Files.newDirectoryStream(directory, "*.json")) {
            for (Path path : paths) {
                if (!path.getFileName().toString().matches(ROW_PATTERN)
                        || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(path) < 1 || Files.size(path) > MAX_ROW
                        || result.size() >= capacity) {
                    throw new IOException("Invalid or over-capacity shadow spool");
                }
                result.add(path);
            }
        }
        result.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return result;
    }

    int pending() {
        return count;
    }

    boolean append(long time, UUID id, byte[] row) throws IOException {
        if (time < 1_000_000_000_000L || time > 9_999_999_999_999L
                || row.length == 0 || row.length > MAX_ROW) {
            throw new IllegalArgumentException("Invalid shadow row");
        }
        Path target = directory.resolve(time + "-" + id + ".json");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(target) != row.length
                    || !java.security.MessageDigest.isEqual(Files.readAllBytes(target), row)) {
                throw new IOException("Conflicting shadow event");
            }
            return true;
        }
        if (count >= capacity) {
            return false;
        }
        Path temp = directory.resolve("write.tmp");
        // The single owner can discard an incomplete, never-published temp file.
        Files.deleteIfExists(temp);
        try {
            forcedWrite(temp, row);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            count++;
        } finally {
            Files.deleteIfExists(temp);
        }
        return true;
    }

    int expire(long now) throws IOException {
        int removed = 0;
        for (Path path : entries()) {
            long time = Long.parseLong(path.getFileName().toString().substring(0, 13));
            if (time < now - retentionMillis) {
                Files.delete(path);
                removed++;
                count--;
            }
        }
        return removed;
    }

    List<Path> batch(int limit) throws IOException {
        return entries().stream().limit(limit).toList();
    }

    byte[] body(List<Path> batch) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write('[');
        boolean first = true;
        for (Path path : batch) {
            if (!first) {
                bytes.write(',');
            }
            first = false;
            bytes.write(Files.readAllBytes(path));
        }
        bytes.write(']');
        return bytes.toByteArray();
    }

    void acknowledge(List<Path> batch) throws IOException {
        for (Path path : batch) {
            Files.delete(path);
            count--;
        }
    }

    private static void forcedWrite(Path file, byte[] bytes) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    @Override
    public void close() throws IOException {
        lock.release();
        lockChannel.close();
    }
}
