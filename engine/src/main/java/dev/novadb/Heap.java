package dev.novadb;

import java.io.*;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.*;

/** Ordered slot directory. Overflow records occupy one slot and a private page chain. */
final class Heap extends AbstractList<List<Object>> implements RandomAccess {
    record Block(int page, int slots, List<Integer> overflow) {
        Block { overflow = List.copyOf(overflow); }
        void retain(Pages.Batch batch) {
            batch.retain(page);
            overflow.forEach(batch::retain);
        }
    }

    private final Pages pages;
    private final List<Column> columns;
    final List<Block> blocks;
    private final int[] ends;
    private final Handles handles;

    /** Keep identity only while a caller still owns a row. Scans can release old entries. */
    private static final class Handle extends WeakReference<List<Object>> {
        final int index;
        Handle(int index, List<Object> row, ReferenceQueue<List<Object>> queue) {
            super(row, queue);
            this.index = index;
        }
    }

    private static final class Handles {
        final ReferenceQueue<List<Object>> released = new ReferenceQueue<>();
        final Map<Integer, Handle> entries = new HashMap<>();

        void put(int index, List<Object> row) {
            for (var ref = released.poll(); ref != null; ref = released.poll())
                entries.remove(((Handle) ref).index, ref);
            entries.put(index, new Handle(index, row, released));
        }
    }

    Heap(Pages pages, List<Column> columns, List<Block> blocks) {
        this(pages, columns, blocks, new Handles());
    }

    private Heap(Pages pages, List<Column> columns, List<Block> blocks, Handles handles) {
        this.handles = handles;
        this.pages = pages;
        this.columns = columns;
        this.blocks = List.copyOf(blocks);
        ends = new int[blocks.size()];
        int size = 0;
        for (int i = 0; i < ends.length; i++) ends[i] = size = Math.addExact(size, blocks.get(i).slots);
    }

    @Override public int size() { return ends.length == 0 ? 0 : ends[ends.length - 1]; }

    @Override public List<Object> get(int index) {
        Objects.checkIndex(index, size());
        var ref = handles.entries.get(index);
        var row = ref == null ? null : ref.get();
        if (row == null) {
            try {
                int block = Arrays.binarySearch(ends, index + 1);
                if (block < 0) block = -block - 1;
                row = decode(blocks.get(block), index - (block == 0 ? 0 : ends[block - 1]));
                handles.put(index, row);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        return row;
    }

    private List<Object> decode(Block block, int slot) throws IOException {
        var data = pages.read(block.page, Pages.HEAP);
        if (data.getInt() != block.slots) throw new IOException("Wrong slot count on page " + block.page);
        int start = Short.toUnsignedInt(data.getShort(4 + 2 * slot));
        int end = slot + 1 == block.slots ? data.limit() : Short.toUnsignedInt(data.getShort(6 + 2 * slot));
        if (start < 4 + 2 * block.slots || end <= start || end > data.limit())
            throw new IOException("Invalid slot on page " + block.page);
        var encoded = new ByteArrayOutputStream(end - start);
        encoded.writeBytes(copy(data.slice(start, end - start)));
        for (int id : block.overflow) encoded.writeBytes(copy(pages.read(id, Pages.OVERFLOW)));
        var in = new DataInputStream(new ByteArrayInputStream(encoded.toByteArray()));
        var row = new ArrayList<Object>(columns.size());
        for (var column : columns) row.add(in.readBoolean() ? column.parse(in.readUTF()) : null);
        if (in.available() != 0) throw new IOException("Unexpected record bytes");
        return Collections.unmodifiableList(row);
    }

    static byte[] copy(ByteBuffer data) {
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        return bytes;
    }

    private static byte[] encode(List<Object> row) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        for (Object value : row) {
            out.writeBoolean(value != null);
            if (value != null) out.writeUTF(value.toString());
        }
        return bytes.toByteArray();
    }

    /** A single pending append reads at most the existing tail block for repacking. */
    static final class Append extends AbstractList<List<Object>> {
        private final Heap base;
        private final List<Object> row;

        Append(Heap base, List<Object> row) {
            this.base = base;
            this.row = row;
        }

        @Override public int size() { return base.size() + 1; }
        @Override public List<Object> get(int i) { return i == base.size() ? row : base.get(i); }

        Heap save(Pages.Batch batch) throws IOException {
            var blocks = new ArrayList<>(base.blocks);
            var packer = new Packer(batch, blocks);
            int start = base.size();
            if (!blocks.isEmpty() && blocks.getLast().overflow.isEmpty())
                start -= blocks.removeLast().slots;
            blocks.forEach(block -> block.retain(batch));
            for (int i = start; i < size(); i++) packer.add(encode(get(i)));
            packer.flush();
            return new Heap(base.pages, base.columns, blocks, base.handles);
        }
    }

    static Heap save(Pages pages, Pages.Batch batch, Table table, Heap old) throws IOException {
        if (table.rows instanceof Append append) return append.save(batch);
        if (old != null && table.rows == old) {
            old.blocks.forEach(block -> block.retain(batch));
            return old;
        }
        var blocks = new ArrayList<Block>();
        var starts = new IdentityHashMap<List<Object>, Integer>();
        if (old != null && old.columns.equals(table.columns)) {
            int start = 0;
            for (var block : old.blocks) {
                starts.put(old.get(start), start);
                start += block.slots;
            }
        }
        var packer = new Packer(batch, blocks);
        var rows = table.rows;
        for (int i = 0; i < rows.size();) {
            Integer previous = starts.get(rows.get(i));
            if (previous != null) {
                int position = previous == 0 ? 0 : Arrays.binarySearch(old.ends, previous) + 1;
                var block = old.blocks.get(position);
                // Repack the final partial page when appending to it.
                if ((position + 1 < old.blocks.size() || i + block.slots == rows.size())
                        && sameRows(rows, i, old, previous, block.slots)) {
                    packer.flush();
                    block.retain(batch);
                    blocks.add(block);
                    i += block.slots;
                    continue;
                }
            }
            packer.add(encode(rows.get(i++)));
        }
        packer.flush();
        var heap = new Heap(pages, table.columns, blocks);
        // Preserve identity for clients holding an unmodified row across commits.
        for (int i = 0; i < rows.size(); i++) heap.handles.put(i, rows.get(i));
        return heap;
    }

    private static boolean sameRows(List<List<Object>> rows, int i, Heap old, int start, int count) {
        if (i + count > rows.size()) return false;
        for (int j = 0; j < count; j++) if (rows.get(i + j) != old.get(start + j)) return false;
        return true;
    }

    private static final class Packer {
        final Pages.Batch batch;
        final List<Block> blocks;
        final List<byte[]> records = new ArrayList<>();
        int bytes = 4;

        Packer(Pages.Batch batch, List<Block> blocks) {
            this.batch = batch;
            this.blocks = blocks;
        }

        void add(byte[] record) throws IOException {
            if (bytes + 2 + record.length > Pages.DATA) flush();
            bytes += 2 + record.length;
            records.add(record);
            if (bytes > Pages.DATA) flush();
        }

        void flush() throws IOException {
            if (records.isEmpty()) return;
            var data = ByteBuffer.allocate(Math.min(bytes, Pages.DATA)).putInt(records.size());
            int offset = 4 + 2 * records.size();
            for (byte[] record : records) {
                data.putShort((short) offset);
                offset += record.length;
            }
            var overflow = new ArrayList<Integer>();
            for (byte[] record : records) {
                int length = Math.min(data.remaining(), record.length);
                data.put(record, 0, length);
                for (int pos = length; pos < record.length; pos += Pages.DATA)
                    overflow.add(batch.put(Pages.OVERFLOW, Arrays.copyOfRange(record, pos, Math.min(pos + Pages.DATA, record.length))));
            }
            blocks.add(new Block(batch.put(Pages.HEAP, data.array()), records.size(), overflow));
            records.clear();
            bytes = 4;
        }
    }
}
