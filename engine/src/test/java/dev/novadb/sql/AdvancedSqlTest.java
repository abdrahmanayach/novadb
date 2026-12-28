package dev.novadb.sql;

import dev.novadb.Database;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AdvancedSqlTest {
    @TempDir Path dir;
    Database db;
    SqlEngine engine;
    Path file;

    @BeforeEach void setup() throws Exception {
        file = dir.resolve("data.nova");
        reopen();
        run("create table t (id int primary key, label text, n int)");
        run("insert into t values (1,'Ab',10)");
        run("insert into t values (2,'Ac',20)");
        run("insert into t values (3,'Ab',null)");
        run("create table u (id int)");
        run("insert into u values (2)");
        run("insert into u values (4)");
    }

    void reopen() throws Exception {
        if (db != null) db.close();
        db = Database.open(file);
        engine = new SqlEngine(db);
    }

    @AfterEach void close() throws Exception { db.close(); }
    SqlResult run(String sql) throws Exception { return engine.execute(sql); }
    List<List<Object>> rows(String sql) throws Exception { return run(sql).rows(); }

    @Test void filteringAndOrdering() throws Exception {
        assertEquals(List.of(List.of(3)), rows("select id from t where id=1 or id=3 and n is null order by label,id desc limit 1"));
        assertEquals(List.of(List.of("Ac")), rows("select distinct label from t where label like 'A_' order by label offset 1"));
        assertEquals(1, rows("select * from t where not (n between 15 and 25) and id in (1,3)").size());
        assertTrue(rows("select * from t where n not in (10,null)").isEmpty());
        assertEquals(Arrays.asList(null, true, false, null), rows("select not null, true or null, false and null, null = null").getFirst());
        assertEquals(2, run("update t set n=coalesce(n,0)+1 where n is null or id=1").affectedRows());
        assertEquals(1, run("delete from t where id not in (1,2) and n=1").affectedRows());
    }

    @Test void joinsAndHandles() throws Exception {
        for (String join : List.of("inner", "left", "right", "full outer")) {
            var result = run("select a.id, b.id as other from t a " + join + " join u b on b.id=a.id");
            assertEquals(switch (join) { case "inner" -> 1; case "left" -> 3; case "right" -> 2; default -> 4; },
                    result.rows().size());
            assertNull(result.table());
        }
        assertEquals(6, rows("select * from t cross join u").size());
        assertEquals(List.of(List.of(1,3)), rows("select a.id,b.id from t a join t b on a.label=b.label and a.id<b.id"));
        assertSame(db.rows("t").getLast(), run("select t.* from t order by id desc").originals().getFirst());
        assertNull(run("select distinct * from t").table());
    }

    @Test void groupsAndEmptyInput() throws Exception {
        assertEquals(List.of(List.of("Ab",2L,1L,1,3,new BigDecimal("10"),new BigDecimal("10"))),
                rows("select label,count(*),count(distinct n),min(id),max(id),sum(n),avg(n) from t group by label having count(*)>1"));
        assertEquals(Arrays.asList(0L,null,null), rows("select count(*),avg(n),max(id) from t where false").getFirst());
        assertTrue(rows("select label from t where false group by label").isEmpty());
    }

    @Test void scalarFunctions() throws Exception {
        assertEquals(List.of("AB", 2024, 12, new BigDecimal("7"), "ok", "bc"),
                rows("select upper(trim(' ab ')),year(date_add('2023-12-31',1)),cast('12' as int),1+2*3,"
                        + "case when true then 'ok' else 1/0 end,substring('abcd',2,2)").getFirst());
    }

    @Test void nestedAndSetQueries() throws Exception {
        assertEquals(List.of(List.of(2)), rows("select id from t where exists(select 1 from u where u.id=t.id)"));
        assertEquals(List.of(List.of(2)), rows("select id from t where id in (select id from u)"));
        assertEquals(List.of(List.of(2)), rows("select id from t where n>(select avg(n) from t)"));
        assertEquals(4, rows("select id from t union select id from u").size());
        assertEquals(5, rows("select id from t union all select id from u").size());
        assertEquals(1, rows("select id from t intersect select id from u").size());
        assertEquals(List.of(List.of(3)), rows("with a as (select id from t except select id from u) select * from (select * from a) b order by id desc limit 1"));
    }

    @Test void viewUpgradeAndReopen() throws Exception {
        // New databases now start at v4. Exercise the original backup contract on a real v2 file.
        file = dir.resolve("data-v2.nova");
        dev.novadb.LegacyFixture.write(file, db);
        reopen();
        var old = Files.readAllBytes(file);
        run("create view v as select id from t where n is null");
        assertArrayEquals(old, Files.readAllBytes(dir.resolve("data-v2.nova.v2.bak")));
        reopen();
        assertNull(run("select * from v").table());
        assertEquals(List.of(List.of(3)), rows("select * from v"));
        assertThrows(IllegalArgumentException.class, () -> run("drop table t"));
        run("update t set n=1 where n is null");
        assertTrue(rows("select * from v").isEmpty());
        run("drop view v");
        reopen();
        assertTrue(db.views().isEmpty());
    }

    @Test void compositeCascadeAndRenames() throws Exception {
        run("create table p(a int,b int,primary key(a,b))");
        run("create table c(x int,y int,foreign key(x,y) references p(a,b) on update cascade on delete cascade)");
        run("insert into p values(1,2)");
        run("insert into c values(1,2)");
        assertThrows(IllegalArgumentException.class, () -> run("insert into p values(1,2)"));
        assertThrows(IllegalArgumentException.class, () -> run("insert into p values(null,2)"));
        assertThrows(IllegalArgumentException.class, () -> run("insert into c values(1,3)"));
        run("alter table p rename column a to z");
        run("alter table p rename to parent");
        reopen();
        run("update parent set z=4");
        assertEquals(List.of(List.of(4,2)), rows("select * from c"));
        run("delete from parent");
        reopen();
        assertTrue(rows("select * from c").isEmpty());
    }

    @Test void typeAndColumnChanges() throws Exception {
        run("alter table t drop column n");
        run("alter table t alter column id type bigint");
        reopen();
        assertEquals(List.of(1L,"Ab"), rows("select * from t").getFirst());
    }

    @Test void setTypesAndScalarMetadata() throws Exception {
        var mixed = run("select id from u union all select 1.5 order by id");
        assertEquals(List.of(new BigDecimal("1.5")), mixed.rows().getFirst());
        assertEquals(dev.novadb.Column.Type.DECIMAL, mixed.columns().getFirst().type());
        assertEquals(dev.novadb.Column.Type.INTEGER, run("select (select max(id) from t)").columns().getFirst().type());
        assertThrows(IllegalArgumentException.class, () -> run("select label from t union select id from u"));
    }

    @Test void cascadesUseOriginalKeysAndRejectInvalidFinalState() throws Exception {
        run("create table child(parent int references t(id) on update cascade on delete cascade)");
        run("insert into child values(1)");
        run("insert into child values(2)");
        run("update t set id=3-id where id<3");
        assertEquals(List.of(List.of(2), List.of(1)), rows("select * from child"));
        run("create table restricts(parent int references t(id))");
        run("insert into restricts values(1)");
        byte[] before = Files.readAllBytes(file);
        assertThrows(IllegalArgumentException.class, () -> run("delete from t"));
        assertArrayEquals(before, Files.readAllBytes(file));
        reopen();
        assertEquals(2, rows("select * from child").size());
    }

    @Test void staleHandlesAndRejectedMutations() throws Exception {
        var old = run("select * from t order by id limit 1").originals().getFirst();
        run("update t set label='new' where id=1");
        assertThrows(IllegalArgumentException.class, () -> db.apply("t", List.of(new Database.Change(old, null))));
        assertThrows(IllegalArgumentException.class, () -> run("update t set n='wrong' where id=999"));
        assertEquals("new", db.rows("t").getFirst().get(1));
    }

    @ParameterizedTest
    @ValueSource(strings={"select id from t join u on t.id=u.id","select label,count(*) from t",
            "select * from t where count(*)=1","select n from t group by label","select sum(count(*)) from t",
            "select (select id from u)","select * from t union select * from u",
            "alter table t modify label int","alter table t rename column label to id",
            "update t set n=10/(id-2)","delete from t where id in ()"})
    void failuresLeaveDataUntouched(String sql) throws Exception {
        var bytes = Files.readAllBytes(file);
        assertThrows(IllegalArgumentException.class, () -> run(sql));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertEquals(3, db.rows("t").size());
    }
}
