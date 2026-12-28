package dev.novadb;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32C;

import static java.nio.file.StandardOpenOption.*;

/** Page zero identifies the file. Only the catalog pointer on page one is overwritten. */
final class Pages implements AutoCloseable {
    static final int SIZE = 4096;
    static final int DATA = SIZE - 16;
    static final int MAGIC = 0x4e4f5641, VERSION = 4;
    static final int HEADER = 1, ROOT = 2, CATALOG = 3, HEAP = 4, OVERFLOW = 5, LEAF = 6, BRANCH = 7;
    private final Path journal;
    private final FileChannel file;
    private final int capacity;
    private final Map<Integer, byte[]> cache = new LinkedHashMap<>(16, .75f, true);
    private final byte[] identity;
    private final BitSet live = new BitSet();
    private int count;
    private int cursor;
    private long reads, hits, writes;
    private boolean poisoned;

    Pages(Path path, boolean create) throws IOException {
        journal = path.resolveSibling(path.getFileName() + ".rollback");
        capacity = Math.clamp(Integer.getInteger("novadb.cache.pages", 256), 2, 65536);
        file = FileChannel.open(path, READ, WRITE);
        try {
            if (create) {
                if (file.size() != 0) throw new IOException("Expected empty staging file");
                var id = UUID.randomUUID();
                var header = ByteBuffer.allocate(SIZE).putInt(MAGIC).putInt(VERSION).putInt(SIZE)
                        .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
                write(0, seal(header.array()));
                write(1, pack(1, ROOT, ByteBuffer.allocate(8).putInt(0).putInt(2).array()));
                file.force(true);
            }
            identity = readRaw(0);
            var header = ByteBuffer.wrap(identity);
            if (header.getInt() != MAGIC || header.getInt() != VERSION || header.getInt() != SIZE)
                throw new IOException("Unknown database header");
            recover();
            var root = payload(readRaw(1), 1, ROOT);
            root.getInt();
            count = root.getInt();
            if (count < 2 || file.size() < (long) count * SIZE) throw new IOException("Truncated database");
            live.set(0, 2);
        } catch (IOException | RuntimeException ex) {
            file.close();
            throw ex;
        }
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes, 0, SIZE - 4);
        return (int) crc.getValue();
    }

    private static byte[] seal(byte[] bytes) {
        ByteBuffer.wrap(bytes).putInt(SIZE - 4, checksum(bytes));
        return bytes;
    }

    private static void verify(byte[] bytes, int id) throws IOException {
        if (bytes.length != SIZE || checksum(bytes) != ByteBuffer.wrap(bytes).getInt(SIZE - 4))
            throw new IOException("Checksum failure on page " + id);
    }

    private static byte[] pack(int id, int kind, byte[] data) {
        if (data.length > DATA) throw new IllegalArgumentException("Page overflow");
        return seal(ByteBuffer.allocate(SIZE).putInt(id).putInt(kind).putInt(data.length).put(data).array());
    }

    private static ByteBuffer payload(byte[] bytes, int id, int kind) throws IOException {
        var page = ByteBuffer.wrap(bytes);
        if (page.getInt() != id || page.getInt() != kind) throw new IOException("Unexpected page " + id);
        int length = page.getInt();
        if (length < 0 || length > DATA) throw new IOException("Invalid page length");
        return page.slice(12, length).asReadOnlyBuffer();
    }

    private byte[] readRaw(int id) throws IOException {
        var buf = ByteBuffer.allocate(SIZE);
        while (buf.hasRemaining())
            if (file.read(buf, (long) id * SIZE + buf.position()) < 0) throw new EOFException("Missing page " + id);
        verify(buf.array(), id);
        reads++;
        return buf.array();
    }

    private void write(int id, byte[] bytes) throws IOException {
        var data = ByteBuffer.wrap(bytes);
        while (data.hasRemaining()) file.write(data, (long) id * SIZE + data.position());
        cache.remove(id);
        writes++;
    }

    // Read-only slices hold a strong reference to their frame even after LRU eviction.
    synchronized ByteBuffer read(int id, int kind) throws IOException {
        if (!usable()) throw new IOException("Page store is closed");
        if (id < 1 || id >= count) throw new IOException("Invalid page address " + id);
        byte[] bytes = cache.get(id);
        if (bytes == null) {
            bytes = readRaw(id);
            if (cache.size() == capacity) cache.remove(cache.keySet().iterator().next());
            cache.put(id, bytes);
        } else hits++;
        return payload(bytes, id, kind);
    }

    int root() throws IOException { return read(1, ROOT).getInt(); }

    void claim(int id) throws IOException {
        if (id < 2 || id >= count || live.get(id)) throw new IOException("Invalid or shared page " + id);
        live.set(id);
    }

    boolean usable() { return file.isOpen() && !poisoned; }
    int count() { return count; }
    int free() { return count - live.cardinality(); }
    long reads() { return reads; }
    long hits() { return hits; }
    long writes() { return writes; }
    int capacity() { return capacity; }

    /** A private allocation set prevents overwriting pages reachable from the committed root. */
    final class Batch implements AutoCloseable {
        private final BitSet next = new BitSet();
        private final int original = count;
        private boolean committed;

        Batch() throws IOException {
            if (poisoned || Files.exists(journal)) throw new IOException("Close and reopen database for recovery");
            cursor = 2;
            next.set(0, 2);
        }

        void retain(int id) {
            if (!live.get(id) || next.get(id)) throw new IllegalStateException("Invalid page reuse");
            next.set(id);
        }

        int put(int kind, byte[] data) throws IOException {
            cursor = live.nextClearBit(cursor);
            if (cursor >= Integer.MAX_VALUE - 1) throw new IOException("Page address space exhausted");
            int id = cursor++;
            next.set(id);
            write(id, pack(id, kind, data));
            count = Math.max(count, id + 1);
            return id;
        }

        void commit(int root) throws IOException {
            file.force(true);
            var tmp = Files.createTempFile(journal.getParent(), "nova-root-", ".pending");
            try {
                try (var out = FileChannel.open(tmp, WRITE)) {
                    var undo = ByteBuffer.allocate(2 * SIZE).put(identity).put(readRaw(1)).flip();
                    while (undo.hasRemaining()) out.write(undo);
                    out.force(true);
                }
                Files.move(tmp, journal, StandardCopyOption.ATOMIC_MOVE);
                try {
                    write(1, pack(1, ROOT, ByteBuffer.allocate(8).putInt(root).putInt(count).array()));
                    file.force(true);
                    Files.delete(journal);
                } catch (IOException failure) {
                    try { recover(); }
                    catch (IOException recovery) {
                        poisoned = true;
                        failure.addSuppressed(recovery);
                    }
                    throw failure;
                }
                committed = true;
                live.clear();
                live.or(next);
            } finally {
                if (!committed) Files.deleteIfExists(tmp);
            }
        }

        @Override public void close() throws IOException {
            if (!committed && !poisoned) {
                count = original;
                file.truncate((long) original * SIZE);
            }
        }
    }

    private void recover() throws IOException {
        if (Files.notExists(journal, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS) || Files.size(journal) != 2 * SIZE)
            throw new IOException("Invalid rollback file");
        byte[] bytes = Files.readAllBytes(journal);
        if (!Arrays.equals(identity, Arrays.copyOf(bytes, SIZE))) throw new IOException("Rollback identity mismatch");
        byte[] old = Arrays.copyOfRange(bytes, SIZE, 2 * SIZE);
        verify(old, 1);
        int oldCount = payload(old, 1, ROOT).getInt(4);
        if (oldCount < 2 || (long) oldCount * SIZE > file.size()) throw new IOException("Invalid rollback size");
        write(1, old);
        file.truncate((long) oldCount * SIZE);
        file.force(true);
        Files.delete(journal);
    }

    @Override public void close() throws IOException { file.close(); }
}
