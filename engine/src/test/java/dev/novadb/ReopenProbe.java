package dev.novadb;

import dev.novadb.sql.SqlEngine;
import java.nio.file.Path;
import java.util.List;

/** Runs outside the test JVM, with no access to its heap or open handles. */
public final class ReopenProbe {
    public static void main(String[] args) throws Exception {
        try (Database db = Database.open(Path.of(args[1]))) {
            var engine = new SqlEngine(db);
            switch (args[0]) {
                case "write" -> {
                    engine.execute("CREATE TABLE people (id INTEGER, name TEXT)");
                    engine.execute("INSERT INTO people VALUES (42, 'ليلى')");
                }
                case "read" -> {
                    if (!engine.execute("SELECT * FROM people WHERE id = 42").rows().equals(List.of(List.of(42, "ليلى")))) {
                        throw new AssertionError("Unexpected rows after restart");
                    }
                }
                default -> throw new IllegalArgumentException("Unknown operation");
            }
        }
    }
}

