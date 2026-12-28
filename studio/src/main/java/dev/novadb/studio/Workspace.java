package dev.novadb.studio;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.Keys;
import dev.novadb.sql.SqlEngine;
import dev.novadb.sql.SqlScript;
import dev.novadb.sql.SqlResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** All methods run on the database worker. UI code receives immutable snapshots. */
final class Workspace implements AutoCloseable {
    record Table(String name, List<Column> columns, Keys keys, List<dev.novadb.Index> indexes) {
        Table(String name, List<Column> columns) { this(name, columns, Keys.EMPTY, List.of()); }
    }
    record Connection(Path file, List<Table> tables) {}
    record Execution(SqlResult result, List<Table> tables, long nanos) {}

    private Database db;
    private Path current;

    Connection connect(Path file, boolean create, boolean demo) throws IOException {
        Path target = file.toAbsolutePath().normalize();
        if (create && Files.exists(target)) throw new IOException("Choose an unused file name.");
        if (target.equals(current)) return new Connection(current, catalog(db));
        if (!create && !demo && Files.notExists(target)) throw new IOException("File not found.");
        boolean seed = demo && Files.notExists(target);
        Database next = Database.open(target);
        try {
            if (seed) Sample.populate(next);
            var schema = catalog(next);
            if (db != null) db.close();
            db = next;
            current = target;
            return new Connection(current, schema);
        } catch (IOException | RuntimeException e) {
            next.close();
            throw e;
        }
    }

    void save(String table, List<Database.Change> changes) throws IOException {
        db.apply(table, changes);
    }

    Execution execute(String sql) throws IOException {
        long start = System.nanoTime();
        var result = new SqlEngine(db).execute(sql);
        return new Execution(result, catalog(db), System.nanoTime() - start);
    }

    record Batch(Execution execution, String failure) {}

    Batch batch(List<SqlScript.Part> parts) throws IOException {
        long start = System.nanoTime();
        var engine = new SqlEngine(db);
        SqlResult last = null;
        int done = 0;
        for (var part : parts) {
            try {
                last = engine.execute(part.sql());
                done++;
            } catch (IOException | IllegalArgumentException failure) {
                if (done == 0) throw failure;
                String message = "Statement " + (done + 1) + " failed. " + done
                        + " completed. Earlier writes were saved. " + failure.getMessage();
                return new Batch(new Execution(last, catalog(db), System.nanoTime() - start), message);
            }
        }
        return new Batch(new Execution(last, catalog(db), System.nanoTime() - start), null);
    }

    private static List<Table> catalog(Database database) {
        var tables = new java.util.ArrayList<Table>();
        var indexes = database.indexes();
        database.tableNames().forEach(n -> tables.add(new Table(n, database.columns(n), database.keys(n),
                indexes.stream().filter(index -> index.table().equals(n)).toList())));
        database.views().keySet().stream().sorted().forEach(n -> tables.add(new Table(n, List.of())));
        return List.copyOf(tables);
    }

    @Override public void close() throws IOException {
        if (db != null) db.close();
    }
}
