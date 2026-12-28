package dev.novadb.studio;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.sql.SqlEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EditsTest {
    @TempDir Path dir;

    @Test void equalRowsRemainDistinctThroughSortEditDeleteAndInsert() throws Exception {
        try (var db = Database.open(dir.resolve("example.nova"))) {
            var sql = new SqlEngine(db);
            sql.execute("create table duplicates (id int, name text)");
            sql.execute("insert into duplicates values (1, 'same')");
            sql.execute("insert into duplicates values (1, 'same')");
            sql.execute("insert into duplicates values (2, 'last')");
            var result = sql.execute("select * from duplicates order by id desc");
            var edits = new Edits(result);
            var changed = List.<Object>of(9, "changed");
            var added = List.<Object>of(3, "added");
            edits.replace(result.rows().get(2), changed);
            edits.replace(result.rows().get(0), null);
            edits.replace(null, added);
            var batch = edits.changes(List.of(added, changed, result.rows().get(1)));
            db.apply("duplicates", batch);
            assertEquals(List.of(List.of(1,"same"), changed, added), db.rows("duplicates"));
            assertThrows(IllegalArgumentException.class, () -> db.apply("duplicates", batch));
            assertNull(sql.execute("select name from duplicates").table());
        }
    }

    @Test void csvKeepsNullSeparateFromText() throws Exception {
        var out = dir.resolve("names.csv");
        var fields = List.of(new Column("name", Column.Type.TEXT), new Column("notes", Column.Type.TEXT));
        List<List<Object>> rows = List.of(Arrays.asList(null, "NULL"), List.of("Hi,\"you\"", "two\nlines"));
        new Results.Export(List.of("name","notes"), rows).write(out);
        assertEquals(rows, Csv.read(out, fields));
    }
}
