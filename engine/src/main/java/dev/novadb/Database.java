package dev.novadb;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** Single-owner embedded database. Close the handle to release its file lock. */
public final class Database implements AutoCloseable {
    private final Path path;
    private final FileChannel lock;
    private final Map<String, Table> tables = new LinkedHashMap<>();
    private PageStore store;
    private long generation;

    private final Map<String, String> views = new LinkedHashMap<>();

    private Database(Path path, FileChannel lock) throws IOException {
        this.path = path;
        this.lock = lock;
        if (PageStore.paged(path)) {
            store = PageStore.open(path);
            refresh();
        } else {
            if (Files.exists(path.resolveSibling(path.getFileName() + ".rollback")))
                throw new IOException("Unexpected rollback file beside legacy database");
            tables.putAll(Snapshot.read(path, views));
        }
    }

    public static Database open(Path file) throws IOException {
        Path absolute = file.toAbsolutePath();
        Path path = absolute.getParent().toRealPath().resolve(absolute.getFileName());
        if (!path.toString().endsWith(".nova") || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Use a regular .nova file");
        }
        // Atomic replacement changes the data file's identity. Lock a stable sibling.
        Path sibling = path.resolveSibling(path.getFileName() + ".lock");
        FileChannel lock = FileChannel.open(sibling, CREATE, WRITE);
        try {
            try {
                if (lock.tryLock() == null) throw new IOException("Database already open");
            } catch (OverlappingFileLockException busy) {
                throw new IOException("Database already open", busy);
            }
            if (Files.notExists(path)) {
                if (Files.exists(path.resolveSibling(path.getFileName() + ".rollback")))
                    throw new IOException("Database missing with pending rollback");
                Path staged = PageStore.stage(path, Map.of(), Map.of(), List.of());
                try { Files.move(staged, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
                finally { Files.deleteIfExists(staged); }
            }
            return new Database(path, lock);
        } catch (IOException | RuntimeException failure) {
            lock.close();
            throw failure;
        }
    }

    public synchronized void createTable(String name, Column... columns) throws IOException {
        createTable(name, List.of(columns), Keys.EMPTY);
    }

    public synchronized void createTable(String name, List<Column> columns, Keys keys) throws IOException {
        requireOpen();
        Column.validateName(name);
        if (views.containsKey(name)) throw new IllegalArgumentException("View exists: " + name);
        if (tables.containsKey(name)) throw new IllegalArgumentException("Table exists: " + name);
        publish(name, new Table(columns, keys));
    }

    public synchronized void insert(String name, Object... values) throws IOException {
        apply(name, List.of(new Change(null, Arrays.asList(values))));
    }

    /** Existing rows are immutable handles from rows(). A null before inserts, a null after deletes. */
    public record Change(List<Object> before, List<?> after) {}

    public synchronized void apply(String name, List<Change> changes) throws IOException {
        Table source = table(name);
        if (changes.isEmpty()) return;
        if (changes.size() == 1 && changes.getFirst().before == null && changes.getFirst().after != null
                && source.rows instanceof Heap heap && source.keys.foreign().isEmpty()
                && source.columns.stream().noneMatch(c -> c.reference() != null)) {
            append(name, source, heap, changes.getFirst().after);
            return;
        }
        var edits = new IdentityHashMap<List<Object>, Change>();
        for (var change : changes) {
            if (change.before == null && change.after == null)
                throw new IllegalArgumentException("Empty row change");
            if (change.before != null && edits.put(change.before, change) != null)
                throw new IllegalArgumentException("Row changed twice");
        }
        var cascades = new Cascades(tables);
        var converter = new Table(source.columns, source.keys);
        converter.sequence = source.sequence;
        for (var row : source.rows) {
            Change change = edits.remove(row);
            if (change == null) continue;
            if (change.after == null) cascades.change(name, row, null);
            else {
                converter.append(change.after);
                cascades.change(name, row, converter.rows.getLast());
            }
        }
        if (!edits.isEmpty()) throw new IllegalArgumentException("Stale row. Refresh the query.");
        commit(cascades.resolve(name, changes.stream().filter(c -> c.before == null).toList()));
    }

    private void append(String name, Table source, Heap heap, List<?> values) throws IOException {
        var converter = new Table(source.columns, source.keys);
        converter.sequence = source.sequence;
        converter.append(values);
        var row = converter.rows.getFirst();
        for (String key : source.keys.primary())
            if (row.get(source.index(key)) == null) throw new IllegalArgumentException("NULL primary key");
        for (var tree : store.trees.values()) {
            var index = tree.index;
            if (!index.table().equals(name) || !index.unique()) continue;
            var key = Table.tuple(row, source.indexes(index.columns()));
            if (!key.contains(null) && !tree.find(source, "=", key).isEmpty())
                throw new IllegalArgumentException("Duplicate key for " + index.name());
        }
        var next = new Table(source.columns, source.keys, new Heap.Append(heap, row));
        next.sequence = converter.sequence;
        var candidate = new LinkedHashMap<>(tables);
        candidate.put(name, next);
        persist(candidate, views, explicit());
    }

    public synchronized void addColumn(String name, Column column) throws IOException {
        Table source = table(name);
        var schema = new ArrayList<>(source.columns);
        schema.add(column);
        var next = new Table(schema, source.keys);
        next.sequence = source.sequence;
        for (var row : source.rows) {
            var values = new ArrayList<>(row);
            values.add(Column.Default.VALUE);
            next.append(values);
        }
        publish(name, next);
    }

    public synchronized void dropTable(String name) throws IOException {
        table(name);
        protectViews(name);
        publish(name, null);
    }

    public synchronized int truncate(String name) throws IOException {
        Table source = table(name);
        publish(name, new Table(source.columns, source.keys));
        return source.rows.size();
    }

    public synchronized List<List<Object>> rows(String name) {
        return List.copyOf(table(name).rows);
    }

    public synchronized List<Column> columns(String name) {
        return table(name).columns;
    }

    public synchronized Keys keys(String name) {
        return table(name).keys;
    }

    public synchronized List<String> tableNames() {
        requireOpen();
        return List.copyOf(tables.keySet());
    }

    private void publish(String name, Table replacement) throws IOException {
        var candidate = new LinkedHashMap<>(tables);
        if (replacement == null) candidate.remove(name);
        else candidate.put(name, replacement);
        commit(candidate);
    }

    public synchronized Map<String, String> views() {
        requireOpen();
        return Map.copyOf(views);
    }

    public synchronized void createView(String name, String sql) throws IOException {
        requireOpen();
        Column.validateName(name);
        if (sql == null || sql.isBlank()) throw new IllegalArgumentException("Missing view query");
        var next = new LinkedHashMap<>(views);
        if (tables.containsKey(name) || next.putIfAbsent(name, sql) != null)
            throw new IllegalArgumentException("Name already in use: " + name);
        persist(tables, next, explicit());
    }

    public synchronized void dropView(String name) throws IOException {
        requireOpen();
        protectViews(name);
        var next = new LinkedHashMap<>(views);
        if (next.remove(name) == null) throw new IllegalArgumentException("Unknown view: " + name);
        persist(tables, next, explicit());
    }

    private void protectViews(String name) {
        for (var view : views.entrySet()) {
            if (!view.getKey().equals(name) && java.util.regex.Pattern.compile("(?i)\\b" + java.util.regex.Pattern.quote(name)
                    + "\\b").matcher(view.getValue()).find())
                throw new IllegalArgumentException("Drop dependent view first: " + view.getKey());
        }
    }

    public synchronized void alter(String name, String field, String replacement, Column type) throws IOException {
        table(name);
        protectViews(name);
        if (field == null) {
            Column.validateName(replacement);
            if (tables.containsKey(replacement) || views.containsKey(replacement))
                throw new IllegalArgumentException("Name already in use");
        }
        var candidate = new SchemaChange(name, field, replacement, type).apply(tables);
        var indexes = explicit().stream().map(index -> {
            if (!index.table().equals(name)) return index;
            if (replacement == null && index.columns().contains(field))
                throw new IllegalArgumentException("Drop index first: " + index.name());
            return new Index(index.name(), field == null ? replacement : name,
                    index.columns().stream().map(c -> c.equals(field) ? replacement : c).toList(),
                    index.unique(), false);
        }).toList();
        commit(candidate, indexes);
    }

    private void commit(Map<String, Table> candidate) throws IOException {
        commit(candidate, explicit().stream().filter(i -> candidate.containsKey(i.table())).toList());
    }

    private List<Index> explicit() {
        return store == null ? List.of() : store.explicit();
    }

    private void commit(Map<String, Table> candidate, List<Index> indexes) throws IOException {
        Table.validate(candidate);
        persist(candidate, views, indexes);
    }

    private void persist(Map<String, Table> candidate, Map<String, String> definitions,
                         List<Index> indexes) throws IOException {
        if (store == null) replace(candidate, definitions, indexes);
        else store.save(candidate, definitions, indexes);
        refresh();
    }

    private void refresh() {
        generation++;
        tables.clear();
        tables.putAll(store.tables);
        views.clear();
        views.putAll(store.views);
    }

    private void replace(Map<String, Table> candidate, Map<String, String> definitions,
                         List<Index> indexes) throws IOException {
        Path staged = PageStore.stage(path, candidate, definitions, indexes);
        try {
            if (store == null) Snapshot.backupLegacyFile(path, Pages.VERSION);
            else store.close();
            try {
                Files.move(staged, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException failure) {
                if (store != null) {
                    store = PageStore.open(path);
                    refresh();
                }
                throw failure;
            }
            store = PageStore.open(path);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    public synchronized void createIndex(String name, String table, List<String> columns, boolean unique)
            throws IOException {
        table(table);
        var indexes = new ArrayList<>(explicit());
        indexes.add(new Index(name, table, columns, unique, false));
        commit(tables, indexes);
    }

    public synchronized void dropIndex(String name) throws IOException {
        requireOpen();
        var indexes = new ArrayList<>(explicit());
        if (!indexes.removeIf(i -> i.name().equals(name)))
            throw new IllegalArgumentException("Unknown user index " + name);
        commit(tables, indexes);
    }

    public synchronized List<Index> indexes() {
        requireOpen();
        return Index.definitions(tables, explicit());
    }

    public synchronized void check() throws IOException {
        requireOpen();
        if (store == null) Snapshot.read(path, new LinkedHashMap<>());
        else try (var independent = PageStore.open(path)) { independent.verify(); }
    }

    public synchronized void vacuum() throws IOException {
        check();
        replace(tables, views, explicit());
        refresh();
    }

    public record Storage(int version, long bytes, int pages, int free, int capacity,
                          long reads, long hits, long writes, Map<String, Integer> rows,
                          Map<String, Integer> dataPages, Map<String, Integer> indexPages) {}

    public synchronized Storage storage() throws IOException {
        requireOpen();
        var rows = new LinkedHashMap<String, Integer>();
        var data = new LinkedHashMap<String, Integer>();
        var indexes = new LinkedHashMap<String, Integer>();
        tables.forEach((name, table) -> {
            rows.put(name, table.rows.size());
            if (table.rows instanceof Heap heap)
                data.put(name, heap.blocks.stream().mapToInt(b -> 1 + b.overflow().size()).sum());
        });
        long bytes = Files.size(path);
        if (store == null) {
            try (var header = new java.io.DataInputStream(Files.newInputStream(path))) {
                header.readInt();
                return new Storage(header.readInt(), bytes, 0, 0, 0, 0, 0, 0, Map.copyOf(rows), Map.of(), Map.of());
            }
        }
        store.trees.forEach((name, tree) -> indexes.put(name, tree.size()));
        var p = store.pages;
        return new Storage(Pages.VERSION, bytes, p.count(), p.free(), p.capacity(), p.reads(), p.hits(), p.writes(),
                Map.copyOf(rows), Map.copyOf(data), Map.copyOf(indexes));
    }

    /** The SQL engine consumes this cursor while holding the database monitor. */
    public synchronized List<List<Object>> scan(String name) {
        var rows = table(name).rows;
        long expected = generation;
        return new java.util.AbstractList<>() {
            @Override public int size() { return rows.size(); }
            @Override public List<Object> get(int index) {
                synchronized (Database.this) {
                    requireOpen();
                    if (expected != generation) throw new java.util.ConcurrentModificationException("Refresh the cursor");
                    return rows.get(index);
                }
            }
        };
    }

    public synchronized List<List<Object>> lookup(Index index, String operator, List<Object> prefix) {
        var table = table(index.table());
        if (store == null) return scan(index.table());
        var tree = store.trees.get(index.name());
        if (tree == null || !tree.index.equals(index) || prefix.isEmpty() || prefix.size() > index.columns().size())
            throw new IllegalArgumentException("Invalid index lookup");
        try {
            return tree.find(table, operator, prefix);
        } catch (IOException invalid) {
            throw new java.io.UncheckedIOException(invalid);
        }
    }

    private Table table(String name) {
        requireOpen();
        Table table = tables.get(name);
        if (table == null) throw new IllegalArgumentException("Unknown table: " + name);
        return table;
    }

    private void requireOpen() {
        if (store != null && !store.pages.usable()) throw new IllegalStateException("Close and reopen database");
        if (!lock.isOpen()) throw new IllegalStateException("Database closed");
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            if (store != null) store.close();
        } finally { lock.close(); }
    }
}
