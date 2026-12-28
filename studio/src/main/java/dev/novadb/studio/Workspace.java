package dev.novadb.studio;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.sql.SqlEngine;
import dev.novadb.sql.SqlResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** All methods run on the database worker. UI code receives immutable snapshots. */
final class Workspace implements AutoCloseable {
    record Table(String name, List<Column> columns) {}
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

    private static List<Table> catalog(Database database) {
        return database.tableNames().stream().map(n -> new Table(n, database.columns(n))).toList();
    }

    @Override public void close() throws IOException {
        if (db != null) db.close();
    }
}
