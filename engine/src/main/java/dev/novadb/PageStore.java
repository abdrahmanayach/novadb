package dev.novadb;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

/** Owns a committed catalog and the page sets it references. */
final class PageStore implements AutoCloseable {
    final Pages pages;
    final Map<String, Table> tables = new LinkedHashMap<>();
    final Map<String, String> views = new LinkedHashMap<>();
    final Map<String, BPlusTree> trees = new LinkedHashMap<>();

    private PageStore(Path path, boolean create) throws IOException {
        pages = new Pages(path, create);
        if (!create) {
            try { load(); }
            catch (IOException | RuntimeException ex) {
                pages.close();
                throw new IOException("Invalid NovaDB page catalog", ex);
            }
        }
    }

    static PageStore open(Path path) throws IOException {
        return new PageStore(path, false);
    }

    static boolean paged(Path path) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(path))) {
            if (in.readInt() != Pages.MAGIC) throw new IOException("Invalid NovaDB signature");
            return in.readInt() == Pages.VERSION;
        }
    }

    /** Stage migration and VACUUM on the same volume, verify from disk, then replace. */
    static Path stage(Path path, Map<String, Table> tables, Map<String, String> views,
                      List<Index> indexes) throws IOException {
        Path temp = Files.createTempFile(path.getParent(), "nova-pages-", ".pending");
        try {
            try (var fresh = new PageStore(temp, true)) {
                fresh.save(tables, views, indexes);
            }
            try (var check = open(temp)) {
                check.verify();
                if (!check.tables.keySet().equals(tables.keySet()) || !check.views.equals(views)
                        || !check.explicit().equals(indexes)) throw new IOException("Migration catalog mismatch");
                for (var entry : tables.entrySet()) {
                    Table source = entry.getValue(), saved = check.tables.get(entry.getKey());
                    if (!source.columns.equals(saved.columns) || !source.keys.equals(saved.keys)
                            || source.sequence != saved.sequence || !source.rows.equals(saved.rows))
                        throw new IOException("Migration mismatch in " + entry.getKey());
                }
            }
            return temp;
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temp);
            throw failure;
        }
    }

    List<Index> explicit() {
        return trees.values().stream().map(t -> t.index).filter(i -> !i.automatic()).toList();
    }

    void verify() throws IOException {
        try {
            for (var table : tables.values()) {
                var checked = new Table(table.columns, table.keys);
                for (var row : table.rows) {
                    checked.append(row);
                    if (!checked.rows.removeLast().equals(row)) throw new IOException("Invalid stored value");
                }
                if (checked.sequence > table.sequence) throw new IOException("Invalid identity sequence");
            }
            Table.validate(tables);
            for (var tree : trees.values()) tree.verify(tables.get(tree.index.table()));
        } catch (UncheckedIOException | IllegalArgumentException invalid) {
            throw new IOException("Database integrity check failed", invalid);
        }
    }

    void save(Map<String, Table> candidate, Map<String, String> definitions, List<Index> indexes) throws IOException {
        var schema = Index.definitions(candidate, indexes);
        var saved = new LinkedHashMap<String, Table>();
        var nextTrees = new LinkedHashMap<String, BPlusTree>();
        var nextViews = new LinkedHashMap<>(definitions);
        try (var batch = pages.new Batch()) {
            for (var entry : candidate.entrySet()) {
                String name = entry.getKey();
                Table table = entry.getValue(), prior = tables.get(name);
                var heap = Heap.save(pages, batch, table, prior == null ? null : (Heap) prior.rows);
                var next = new Table(table.columns, table.keys, heap);
                next.sequence = table.sequence;
                saved.put(name, next);
            }
            for (var index : schema) {
                Table table = candidate.get(index.table());
                BPlusTree tree = trees.get(index.name());
                if (tree == null || !tree.index.equals(index) || !tables.get(index.table()).columns.equals(table.columns))
                    tree = new BPlusTree(pages, index, table, List.of(), List.of());
                if (tree == trees.get(index.name()) && table == tables.get(index.table())) tree.retain(batch);
                else if (table.rows instanceof Heap.Append) tree = tree.insert(batch, table);
                else tree = tree.build(batch, table);
                nextTrees.put(index.name(), tree);
            }
            byte[] catalog = encode(saved, nextViews, nextTrees);
            int root = 0;
            for (int end = catalog.length; end > 0;) {
                int start = Math.max(0, end - (Pages.DATA - 4));
                var data = ByteBuffer.allocate(4 + end - start).putInt(root).put(catalog, start, end - start);
                root = batch.put(Pages.CATALOG, data.array());
                end = start;
            }
            batch.commit(root);
        }
        tables.clear();
        tables.putAll(saved);
        views.clear();
        views.putAll(nextViews);
        trees.clear();
        trees.putAll(nextTrees);
    }

    private static byte[] encode(Map<String, Table> tables, Map<String, String> views,
                                 Map<String, BPlusTree> trees) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(tables.size());
        for (var entry : tables.entrySet()) {
            out.writeUTF(entry.getKey());
            Snapshot.writeSchema(out, entry.getValue());
            var heap = (Heap) entry.getValue().rows;
            out.writeInt(heap.blocks.size());
            for (var block : heap.blocks) {
                out.writeInt(block.page());
                out.writeInt(block.slots());
                addresses(out, block.overflow());
            }
        }
        out.writeInt(views.size());
        for (var entry : views.entrySet()) {
            out.writeUTF(entry.getKey());
            out.writeUTF(entry.getValue());
        }
        out.writeInt(trees.size());
        for (var tree : trees.values()) {
            var index = tree.index;
            out.writeUTF(index.name());
            out.writeUTF(index.table());
            out.writeUTF(String.join(",", index.columns()));
            out.writeBoolean(index.unique());
            out.writeBoolean(index.automatic());
            addresses(out, tree.leaves);
            addresses(out, tree.branches);
        }
        return bytes.toByteArray();
    }

    private static void addresses(DataOutputStream out, List<Integer> ids) throws IOException {
        out.writeInt(ids.size());
        for (int id : ids) out.writeInt(id);
    }

    private List<Integer> addresses(DataInputStream in) throws IOException {
        int size = count(in);
        var ids = new ArrayList<Integer>();
        for (int i = 0; i < size; i++) {
            int id = in.readInt();
            pages.claim(id);
            ids.add(id);
        }
        return ids;
    }

    private static int count(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > in.available()) throw new IOException("Invalid catalog count");
        return size;
    }

    private void load() throws IOException {
        var encoded = new ByteArrayOutputStream();
        int id = pages.root();
        while (id != 0) {
            pages.claim(id);
            var page = pages.read(id, Pages.CATALOG);
            id = page.getInt();
            encoded.writeBytes(Heap.copy(page));
        }
        var in = new DataInputStream(new ByteArrayInputStream(encoded.toByteArray()));
        int tableCount = count(in);
        for (int i = 0; i < tableCount; i++) {
            String name = in.readUTF();
            Column.validateName(name);
            var schema = Snapshot.readSchema(in);
            int length = count(in);
            var blocks = new ArrayList<Heap.Block>();
            for (int j = 0; j < length; j++) {
                int page = in.readInt();
                pages.claim(page);
                int slots = in.readInt();
                var overflow = addresses(in);
                if (slots < 1 || slots > Pages.DATA / 3 || !overflow.isEmpty() && slots != 1 || overflow.size() > 4200)
                    throw new IOException("Invalid slot directory");
                blocks.add(new Heap.Block(page, slots, overflow));
            }
            var table = new Table(schema.columns, schema.keys, new Heap(pages, schema.columns, blocks));
            table.sequence = schema.sequence;
            if (tables.put(name, table) != null) throw new IOException("Duplicate table");
        }
        int viewCount = count(in);
        for (int i = 0; i < viewCount; i++) {
            String name = in.readUTF();
            Column.validateName(name);
            if (tables.containsKey(name) || views.put(name, in.readUTF()) != null) throw new IOException("Duplicate view");
        }
        int indexCount = count(in);
        for (int i = 0; i < indexCount; i++) {
            var index = new Index(in.readUTF(), in.readUTF(), List.of(in.readUTF().split(",")),
                    in.readBoolean(), in.readBoolean());
            var table = tables.get(index.table());
            if (table == null) throw new IOException("Missing indexed table");
            var tree = new BPlusTree(pages, index, table, addresses(in), addresses(in));
            if (trees.put(index.name(), tree) != null) throw new IOException("Duplicate index");
        }
        if (!Index.definitions(tables, explicit()).equals(trees.values().stream().map(t -> t.index).toList()))
            throw new IOException("Index catalog mismatch");
        if (in.available() != 0) throw new IOException("Trailing catalog data");
    }

    @Override public void close() throws IOException { pages.close(); }
}
