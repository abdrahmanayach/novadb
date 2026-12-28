package dev.novadb.studio;

import dev.novadb.Column;
import dev.novadb.sql.SqlScript;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SqlToolsTest {
    @Test void scriptBoundaries() {
        var parts = SqlScript.parse("-- ;\nselect ';'';'; /* ; */ delete from t; -- more");
        assertEquals(2, parts.size());
        assertNull(parts.getFirst().warning());
        assertTrue(parts.getLast().warning().contains("ALL"));
        assertThrows(IllegalArgumentException.class, () -> SqlScript.parse("delete from t; select @"));
    }

    @Test void formatterKeepsLiteralsAndComments() {
        String text = "select 'from;  x' from t -- where\n where id=1;";
        String formatted = SqlTools.format(text);
        assertEquals("SELECT 'from;  x'\nFROM t -- where\nWHERE id=1;", formatted);
        assertEquals(formatted, SqlTools.format(formatted));
        assertEquals(1, SqlScript.parse(formatted).size());
    }

    @Test void completionUsesAliasesAndKeywords() {
        var catalog = List.of(new Workspace.Table("things", List.of(new Column("id", Column.Type.INTEGER))));
        assertEquals(List.of("id"), SqlTools.complete("select t.i from things t", 10, catalog).options());
        assertEquals(List.of("things"), SqlTools.complete("select * from th", 16, catalog).options());
        assertTrue(SqlTools.complete("sel", 3, catalog).options().contains("SELECT"));
    }

    @Test void stopsAfterFailureAndRefreshesCatalog(@TempDir Path dir) throws Exception {
        try (var workspace = new Workspace()) {
            workspace.connect(dir.resolve("test.nova"), true, false);
            var batch = workspace.batch(SqlScript.parse("create table t(id int); insert into t values('bad'); drop table t"));
            assertTrue(batch.failure().contains("Statement 2"));
            assertEquals(1, batch.execution().tables().size());
            var next = workspace.batch(SqlScript.parse("insert into t values(1); select * from t"));
            assertNull(next.failure());
            assertEquals(List.of(List.of(1)), next.execution().result().rows());
        }
    }
}
