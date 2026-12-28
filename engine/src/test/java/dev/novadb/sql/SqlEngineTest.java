package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Database;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SqlEngineTest {
    @TempDir Path dir;
    private Database db;
    private SqlEngine sql;

    @BeforeEach
    void open() throws IOException {
        db = Database.open(dir.resolve("test.nova"));
        sql = new SqlEngine(db);
        sql.execute("CrEaTe TABLE People (ID INT, name TEXT);");
    }

    @AfterEach
    void close() throws IOException {
        db.close();
    }

    @Test
    void preservesLiteralsAndReportsCounts() throws IOException {
        var insert = sql.execute("INSERT INTO people VALUES (-2147483648, 'O''Neil; -- 東京'); -- ok");
        assertEquals(1, insert.affectedRows());
        var query = sql.execute("select * from PEOPLE where name = 'O''Neil; -- 東京'");
        assertEquals(db.columns("people"), query.columns());
        assertEquals(List.of(List.of(Integer.MIN_VALUE, "O'Neil; -- 東京")), query.rows());
        assertThrows(UnsupportedOperationException.class, () -> query.rows().getFirst().clear());
    }

    @Test
    void sortsNumericallyBeforeLimitingAndProjecting() throws IOException {
        sql.execute("insert into people values (2, 'A')");
        sql.execute("insert into people values (10, 'B')");
        sql.execute("insert into people values (10, 'C')");
        sql.execute("insert into people values (20, 'D')");
        var result = sql.execute("""
                SELECT name FROM people
                WHERE id < 20
                ORDER BY id DESC LIMIT 2;
                """);
        assertEquals(List.of(new Column("name", Column.Type.TEXT)), result.columns());
        assertEquals(List.of(List.of("B"), List.of("C")), result.rows());
        assertEquals(List.of(List.of(2)), sql.execute(
                "select id from people order by name asc limit 1").rows());
    }

    @Test
    void emptyResultRetainsProjectedSchema() throws IOException {
        var result = sql.execute("select name, id from people limit 0");
        assertEquals(db.columns("people").reversed(), result.columns());
        assertTrue(result.rows().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"=,1", "!=,2", "<>,2", "<,1", ">,1", "<=,2", ">=,2"})
    void comparesIntegers(String operator, int expected) throws IOException {
        for (int id = 0; id <= 2; id++) {
            sql.execute("insert into people values (" + id + ", '')");
        }
        assertEquals(expected, sql.execute("select * from people where id " + operator + " 1").rows().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "insert into people values (1, 'ok'); select * from people",
            "create table other (x int); garbage",
            "create table other (x int, x text)",
            "create table other (x invalidtype)",
            "insert into people values (2147483648, 'a')",
            "insert into people values ('1', 'a')",
            "insert into people values (1, 'unclosed)",
            "insert into people values (1, 'a') ';'",
            "insert into people values (1)",
            "select * from people where id = '1'",
            "select bad from people",
            "select * from people order by bad limit 0",
            "select * from people where bad = 0",
            "select * from people limit -1",
            "select * from missing",
            "select * from people where name '=' 'x'",
            "-- no statement"
    })
    void rejectedInputPreservesFileAndState(String statement) throws IOException {
        Path file = dir.resolve("test.nova");
        byte[] before = Files.readAllBytes(file);
        assertThrows(IllegalArgumentException.class, () -> sql.execute(statement));
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(List.of("people"), db.tableNames());
        assertTrue(db.rows("people").isEmpty());
    }

    @Test
    void pointsToSyntaxError() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> sql.execute("select id from people\nwhere id = @"));
        assertTrue(error.getMessage().contains("line 2, column 12"));
    }
}
