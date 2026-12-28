package dev.novadb.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceTest {
    @TempDir Path dir;

    @Test void sampleOnlySeedsOnce() throws IOException {
        Path path = dir.resolve("demo.nova");
        try (var db = new Workspace()) {
            assertEquals(4, db.connect(path, false, true).tables().size());
            assertEquals(18, db.execute(Sample.QUERY).result().rows().size());
            db.execute("INSERT INTO offices VALUES (7, 'Rome')");
        }
        try (var db = new Workspace()) {
            db.connect(path, false, true);
            assertEquals(5, db.execute("SELECT * FROM offices").result().rows().size());
        }
    }

    @Test void failedSwitchKeepsCurrentDatabase() throws IOException {
        try (var db = new Workspace()) {
            Path path = dir.resolve("example.nova");
            assertTrue(db.connect(path, true, false).tables().isEmpty());
            db.execute("CREATE TABLE users (name TEXT)");
            db.execute("INSERT INTO users VALUES ('Leila')");
            assertThrows(IOException.class, () -> db.connect(path, true, false));
            Path bad = Files.writeString(dir.resolve("bad.nova"), "invalid");
            assertThrows(IOException.class, () -> db.connect(bad, false, false));
            assertEquals("Leila", db.execute("SELECT name FROM users").result().rows().getFirst().getFirst());
        }
    }

    @Test void createAndOpenAreDistinctAndNeverOverwrite() throws IOException {
        var path = dir.resolve("ledger.nova");
        try (var work = new Workspace()) {
            assertThrows(IOException.class, () -> work.connect(path, false, false));
            assertFalse(Files.exists(path));
            assertTrue(work.connect(path, true, false).tables().isEmpty());
            work.execute("CREATE TABLE ledger (amount INT)");
            work.execute("INSERT INTO ledger VALUES (42)");
        }
        byte[] saved = Files.readAllBytes(path);
        try (var work = new Workspace()) {
            assertThrows(IOException.class, () -> work.connect(path, true, false));
            assertEquals("ledger", work.connect(path, false, false).tables().getFirst().name());
            assertEquals(List.of(List.of(42)), work.execute("SELECT * FROM ledger").result().rows());
            assertArrayEquals(saved, Files.readAllBytes(path));
        }
    }

    @Test void csvPreservesQuotesAndLineBreaks() throws IOException {
        Path csv = dir.resolve("out.csv");
        new Results.Export(List.of("name"), List.of(List.of("ميا, \"Lin\"\nKim"))).write(csv);
        assertEquals("\"name\"\r\n\"ميا, \"\"Lin\"\"\nKim\"\r\n", Files.readString(csv));
    }
}
