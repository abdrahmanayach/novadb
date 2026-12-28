package dev.novadb;

import dev.novadb.sql.SqlEngine;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MutationTest {
    @TempDir Path dir;
    Database db;
    SqlEngine sql;
    Path file;

    @BeforeEach void open() throws Exception {
        file = dir.resolve("accounts.nova");
        db = Database.open(file);
        sql = new SqlEngine(db);
    }

    @AfterEach void close() throws Exception { db.close(); }

    @Test void foreignKeysDefaultsAndIdentitySurviveRestart() throws Exception {
        sql.execute("create table teams (id int primary key autoincrement, name varchar(12) unique not null)");
        sql.execute("create table users (team int references teams(id), points int default 5 check (points >= 0))");
        sql.execute("insert into teams (name) values ('First')");
        sql.execute("insert into teams (name) values ('Second')");
        sql.execute("insert into users (team) values (1)");
        assertEquals(List.of(List.of(1,5)), db.rows("users"));
        sql.execute("delete from teams where id = 2");
        db.close();
        open();
        sql.execute("insert into teams (name) values ('Third')");
        assertEquals(3, db.rows("teams").getLast().getFirst());
        for (String bad : List.of("delete from teams", "truncate table teams", "drop table teams",
                "update teams set id = 10", "update users set points = -1",
                "insert into teams values (1, 'bad')", "insert into teams values (4, 'Third')",
                "insert into teams values (4, null)", "update users set team = 999",
                "insert into teams values (4, 'too many letters')")) {
            assertThrows(IllegalArgumentException.class, () -> sql.execute(bad), bad);
        }
    }

    @Test void allTypesAndNullsRoundTrip() throws Exception {
        sql.execute("create table items (a boolean, b bigint, c decimal, d double, e date, f datetime, g blob, h text)");
        sql.execute("insert into items values (true, 9223372036854775807, 123.456, 0.7, '2024-02-29', '2025-02-01 08:30', 'CAFE', null)");
        var expected = db.rows("items");
        db.close();
        open();
        assertEquals(expected, sql.execute("select * from items where h is null").rows());
        assertTrue(sql.execute("select h from items where h is not null").rows().isEmpty());
        assertEquals(1, sql.execute("update items set a = false, h = 'ok' where c >= 123.4").affectedRows());
        assertEquals(0, sql.execute("delete from items where h = null").affectedRows());
        assertEquals(1, sql.execute("delete from items where a = false").affectedRows());
    }

    @Test void atomicMultirowWritesAndSchemaChanges() throws Exception {
        sql.execute("create table books (id int primary key)");
        sql.execute("insert into books values (1)");
        sql.execute("insert into books values (2)");
        var old = Files.readAllBytes(file);
        assertThrows(IllegalArgumentException.class, () -> sql.execute("update books set id = 3"));
        assertThrows(IllegalArgumentException.class, () -> sql.execute("alter table books add author text not null"));
        assertThrows(IllegalArgumentException.class, () -> sql.execute("delete from books; junk"));
        assertArrayEquals(old, Files.readAllBytes(file));
        assertEquals(List.of(List.of(1), List.of(2)), db.rows("books"));
        db.close();
        open();
        assertEquals(List.of(List.of(1), List.of(2)), db.rows("books"));
        sql.execute("alter table books add column author text default 'Ada'");
        assertEquals(2, sql.execute("select * from books where author = 'Ada'").rows().size());
        assertEquals(2, sql.execute("truncate table books").affectedRows());
        sql.execute("drop table books");
        assertTrue(db.tableNames().isEmpty());
    }

    @Test void versionOneUpgradeBacksUpOriginalBytes() throws Exception {
        var legacy = dir.resolve("legacy.nova");
        var buffer = new java.io.ByteArrayOutputStream();
        var data = new java.io.DataOutputStream(buffer);
        data.writeInt(0x4E4F5641);
        data.writeInt(1);
        data.writeInt(1);
        data.writeUTF("legacy");
        data.writeInt(1);
        data.writeUTF("id");
        data.writeUTF("INTEGER");
        data.writeInt(1);
        data.writeInt(7);
        var crc = new java.util.zip.CRC32C();
        crc.update(buffer.toByteArray());
        data.writeInt((int) crc.getValue());
        byte[] original = buffer.toByteArray();
        Files.write(legacy, original);
        try (var old = Database.open(legacy)) {
            assertEquals(List.of(List.of(7)), old.rows("legacy"));
            assertArrayEquals(original, Files.readAllBytes(legacy));
            old.insert("legacy", 8);
            old.insert("legacy", 9);
        }
        assertArrayEquals(original, Files.readAllBytes(dir.resolve("legacy.nova.v1.bak")));
        try (var migrated = Database.open(legacy)) {
            assertEquals(3, migrated.rows("legacy").size());
        }
    }

    @Test void confirmationHandlesCommentsAndWhitespace() {
        assertTrue(SqlEngine.confirmation("-- test\n DELETE FROM people").contains("ALL"));
        assertNull(SqlEngine.confirmation("select * from people where name = 'DROP'"));
    }
}
