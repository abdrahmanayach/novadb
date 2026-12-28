package dev.novadb;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {
    @TempDir Path dir;
    private static final Column ID = new Column("id", Column.Type.INTEGER);
    private static final Column NAME = new Column("name", Column.Type.TEXT);

    private Path file() {
        return dir.resolve("sample.nova");
    }

    @Test
    void separateProcessesCanWriteAndRead() throws Exception {
        probe("write");
        probe("read");
    }

    private void probe(String action) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                ReopenProbe.class.getName(), action, file().toString()).inheritIO().start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test
    void preservesSchemaAndRowOrder() throws IOException {
        try (var db = Database.open(file())) {
            db.createTable("people", ID, NAME);
            db.createTable("empty", ID);
            db.insert("people", -1, "");
            db.insert("people", 2, "東京 🎈");
        }
        try (var db = Database.open(file())) {
            assertEquals(List.of("people", "empty"), db.tableNames());
            assertEquals(List.of(ID, NAME), db.columns("people"));
            assertEquals(List.of(List.of(-1, ""), List.of(2, "東京 🎈")), db.rows("people"));
            assertTrue(db.rows("empty").isEmpty());
        }
    }

    @Test
    void rejectsInvalidSchemasAndValues() throws IOException {
        try (var db = Database.open(file())) {
            assertThrows(IllegalArgumentException.class, () -> db.createTable("a", ID, ID));
            assertThrows(IllegalArgumentException.class, () -> db.createTable("bad name", ID));
            db.createTable("a", ID);
            assertThrows(IllegalArgumentException.class, () -> db.createTable("a", NAME));
            assertThrows(IllegalArgumentException.class, () -> db.insert("a", "1"));
            assertThrows(IllegalArgumentException.class, () -> db.insert("a", 1, 2));
            assertThrows(IllegalArgumentException.class, () -> db.insert("missing", 1));
            assertTrue(db.rows("a").isEmpty());
        }
    }

    @Test
    void failedWriteLeavesMemoryAndFileIntact() throws IOException {
        try (var db = Database.open(file())) {
            db.createTable("a", NAME);
            db.insert("a", "kept");
            byte[] before = Files.readAllBytes(file());
            assertThrows(IOException.class, () -> db.insert("a", "x".repeat(65536)));
            assertEquals(List.of(List.of("kept")), db.rows("a"));
            assertArrayEquals(before, Files.readAllBytes(file()));
        }
    }

    @Test
    void lockAndHandleLifetimesMatch() throws IOException {
        Database first = Database.open(file());
        try (first) {
            assertThrows(IOException.class, () -> Database.open(file()));
        }
        assertThrows(IllegalStateException.class, first::tableNames);
        try (var next = Database.open(file())) {
            assertTrue(next.tableNames().isEmpty());
        }
    }

    @Test
    void refusesCorruptionWithoutReplacingData() throws IOException {
        try (var db = Database.open(file())) {
            db.createTable("a", ID);
        }
        byte[] bytes = Files.readAllBytes(file());
        bytes[12] ^= 1;
        Files.write(file(), bytes);
        assertThrows(IOException.class, () -> Database.open(file()));
        assertArrayEquals(bytes, Files.readAllBytes(file()));
        Files.write(file(), new byte[3]);
        assertThrows(IOException.class, () -> Database.open(file()));
    }
}
