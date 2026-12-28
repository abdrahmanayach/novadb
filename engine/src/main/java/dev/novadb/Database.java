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
    private final Map<String, Table> tables;

    private Database(Path path, FileChannel lock, Map<String, Table> tables) {
        this.path = path;
        this.lock = lock;
        this.tables = tables;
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
                Snapshot.write(path, new LinkedHashMap<>());
            }
            return new Database(path, lock, Snapshot.read(path));
        } catch (IOException | RuntimeException failure) {
            lock.close();
            throw failure;
        }
    }

    public synchronized void createTable(String name, Column... columns) throws IOException {
        requireOpen();
        Column.validateName(name);
        if (tables.containsKey(name)) throw new IllegalArgumentException("Table exists: " + name);
        publish(name, new Table(List.of(columns)));
    }

    public synchronized void insert(String name, Object... values) throws IOException {
        apply(name, List.of(new Change(null, Arrays.asList(values))));
    }

    /** Existing rows are immutable handles from rows(). A null before inserts, a null after deletes. */
    public record Change(List<Object> before, List<?> after) {}

    public synchronized void apply(String name, List<Change> changes) throws IOException {
        Table source = table(name);
        if (changes.isEmpty()) return;
        var edits = new IdentityHashMap<List<Object>, Change>();
        for (var change : changes) {
            if (change.before == null && change.after == null)
                throw new IllegalArgumentException("Empty row change");
            if (change.before != null && edits.put(change.before, change) != null)
                throw new IllegalArgumentException("Row changed twice");
        }
        Table next = new Table(source.columns);
        next.sequence = source.sequence;
        for (var row : source.rows) {
            Change change = edits.remove(row);
            if (change == null) next.rows.add(row);
            else if (change.after != null) next.append(change.after);
        }
        if (!edits.isEmpty()) throw new IllegalArgumentException("Stale row. Refresh the query.");
        for (var change : changes) {
            if (change.before == null) next.append(change.after);
        }
        publish(name, next);
    }

    public synchronized void addColumn(String name, Column column) throws IOException {
        Table source = table(name);
        var schema = new ArrayList<>(source.columns);
        schema.add(column);
        var next = new Table(schema);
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
        publish(name, null);
    }

    public synchronized int truncate(String name) throws IOException {
        Table source = table(name);
        publish(name, new Table(source.columns));
        return source.rows.size();
    }

    public synchronized List<List<Object>> rows(String name) {
        return List.copyOf(table(name).rows);
    }

    public synchronized List<Column> columns(String name) {
        return table(name).columns;
    }

    public synchronized List<String> tableNames() {
        requireOpen();
        return List.copyOf(tables.keySet());
    }

    private void publish(String name, Table replacement) throws IOException {
        var candidate = new LinkedHashMap<>(tables);
        if (replacement == null) candidate.remove(name);
        else candidate.put(name, replacement);
        Table.validate(candidate);
        Snapshot.write(path, candidate);
        tables.clear();
        tables.putAll(candidate);
    }

    private Table table(String name) {
        requireOpen();
        Table table = tables.get(name);
        if (table == null) throw new IllegalArgumentException("Unknown table: " + name);
        return table;
    }

    private void requireOpen() {
        if (!lock.isOpen()) throw new IllegalStateException("Database closed");
    }

    @Override
    public synchronized void close() throws IOException {
        lock.close();
    }
}
