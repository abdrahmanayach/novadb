package dev.novadb;

import dev.novadb.sql.SqlEngine;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PageStoreTest {
    @TempDir Path dir;
    Path path;
    Database db;
    SqlEngine sql;

    @BeforeEach void start() throws IOException {
        path = dir.resolve("test.nova");
        reopen();
    }

    @AfterEach void finish() throws IOException { db.close(); }

    void reopen() throws IOException {
        if (db != null) db.close();
        db = Database.open(path);
        sql = new SqlEngine(db);
    }

    void populate(int count) throws IOException {
        sql.execute("create table t(id int primary key, grp int, label text)");
        var changes = new ArrayList<Database.Change>();
        for (int i = count - 1; i >= 0; i--)
            changes.add(new Database.Change(null, Arrays.asList(i, i % 7, i % 13 == 0 ? null : "v" + i)));
        db.apply("t", changes);
    }

    @Test void appendSplitsAndRebalancesDuplicateKeys() throws IOException {
        populate(128);
        sql.execute("create index g on t(grp)");
        sql.execute("create unique index text_idx on t(label)");
        for (int i = 0; i < 160; i++) db.insert("t", 1000 - i, 3, "new" + i);
        reopen();
        db.check();
        assertEquals(178, sql.execute("select * from t where grp=3").rows().size());
        assertEquals(1, sql.execute("select * from t where id=912").rows().size());
        assertThrows(IllegalArgumentException.class, () -> db.insert("t", 2000, 5, "new100"));
        sql.execute("delete from t where id>100");
        db.check();
        assertEquals(101, db.rows("t").size());
    }

    @Test void tinyCacheReopensOverflowAndEvictsPages() throws IOException {
        String previous = System.getProperty("novadb.cache.pages");
        try {
            System.setProperty("novadb.cache.pages", "2");
            populate(3000);
            reopen();
            assertEquals(2, db.storage().capacity());
            db.check();
            sql.execute("select * from t where id=2000");
            assertTrue(db.storage().hits() > 0);
            sql.execute("insert into t values(4000,8,'tail')");
            db.check();
        } finally {
            if (previous == null) System.clearProperty("novadb.cache.pages");
            else System.setProperty("novadb.cache.pages", previous);
        }
    }

    @Test void expiredScanCannotReadRecycledPages() throws IOException {
        populate(100);
        var stale = db.scan("t");
        db.insert("t", 101, 5, "new");
        assertThrows(ConcurrentModificationException.class, () -> stale.getFirst());
    }

    @Test void failedUpgradeKeepsLegacyFileAndAllowsRetry() throws IOException {
        populate(15);
        path = dir.resolve("v2.nova");
        LegacyFixture.write(path, db);
        byte[] original = Files.readAllBytes(path);
        reopen();
        assertThrows(IOException.class, () -> db.insert("t", 16, 2, "x".repeat(65536)));
        assertArrayEquals(original, Files.readAllBytes(path));
        assertEquals(2, db.storage().version());
        Files.writeString(dir.resolve("v2.nova.v2.bak"), "previous");
        db.insert("t", 16, 2, "second attempt");
        assertEquals("previous", Files.readString(dir.resolve("v2.nova.v2.bak")));
        try (var backups = Files.newDirectoryStream(dir, "v2.nova.*.v2.bak")) {
            assertArrayEquals(original, Files.readAllBytes(backups.iterator().next()));
        }
        db.check();
    }

    @Test void abandonedPrivatePagesAreInvisible() throws IOException {
        populate(40);
        db.close();
        try (var pages = new Pages(path, false)) {
            // Reserve existing pages so that this abandoned write appends to the file.
            for (int i = 2; i < pages.count(); i++) pages.claim(i);
            var batch = pages.new Batch();
            batch.put(Pages.HEAP, new byte[]{1,2,3});
            // Simulate termination before publication by closing only the file handle.
        }
        reopen();
        assertEquals(40, db.rows("t").size());
        db.check();
        db.insert("t", 91, 4, "after");
        reopen();
        assertEquals(41, db.rows("t").size());
    }

    @Test void shallowOpenAndIndexedPointRead() throws IOException {
        populate(17000);
        reopen();
        long reads = db.storage().reads();
        assertTrue(reads < 12);
        assertEquals(List.of(List.of(15001)), sql.execute("select id from t where id=15001").rows());
        long point = db.storage().reads() - reads;
        System.out.println("17,000 rows: open reads=" + reads + ", point lookup additional pages=" + point);
        assertTrue(point < db.storage().dataPages().get("t"));
        sql.execute("delete from t where id >= 80");
        reopen();
        assertEquals(1, db.storage().indexPages().values().iterator().next());
        assertEquals(80, db.rows("t").size());
        db.check();
    }

    @Test void indexAndScanAgreeAcrossSplitsAndNulls() throws IOException {
        populate(1100);
        var filters = List.of("grp=4", "grp=6 and label='v6'", "grp between 2 and 5", "grp<2", "grp>=5",
                "grp>0 and id<75", "grp=1 or grp=4", "grp=1.5", "label is null", "grp=0 and label like 'v1%'");
        var expected = new ArrayList<List<List<Object>>>();
        for (String filter : filters) expected.add(sql.execute("select * from t where " + filter).rows());
        sql.execute("create index composite on t(grp,label)");
        reopen();
        for (int i = 0; i < filters.size(); i++)
            assertEquals(expected.get(i), sql.execute("select * from t where " + filters.get(i)).rows(), filters.get(i));
        sql.execute("update t set grp=9 where grp=1");
        assertEquals(157, sql.execute("select * from t where grp=9").rows().size());
        sql.execute("alter table t rename column grp to category");
        sql.execute("alter table t rename to renamed");
        assertEquals(157, sql.execute("select * from renamed where category=9").rows().size());
        assertThrows(IllegalArgumentException.class, () -> sql.execute("alter table renamed drop category"));
        sql.execute("drop index composite");
        sql.execute("alter table renamed drop column category");
        reopen();
        assertEquals(1, sql.execute("show indexes").rows().size());
        db.check();
    }

    @Test void uniqueIndexesAndFailedWrites() throws IOException {
        populate(350);
        assertThrows(IllegalArgumentException.class, () -> sql.execute("create unique index bad on t(grp)"));
        sql.execute("create unique index labels on t(label)");
        assertThrows(IllegalArgumentException.class, () -> sql.execute("insert into t values(999,0,'v1')"));
        assertThrows(IllegalArgumentException.class, () -> sql.execute("update t set label='same'"));
        assertThrows(IllegalArgumentException.class, () -> sql.execute("create index labels on t(id)"));
        sql.execute("insert into t values(999,0,null)");
        reopen();
        db.check();
        assertEquals(351, db.rows("t").size());
        assertEquals(2, db.indexes().size());
    }

    @Test void overflowBeyondSnapshotLimitAndCompaction() throws IOException {
        sql.execute("create table notes (id int, body text)");
        String text = "東京".repeat(10000);
        var changes = new ArrayList<Database.Change>();
        for (int i = 0; i < 290; i++) changes.add(new Database.Change(null, List.of(i, text)));
        db.apply("notes", changes);
        long before = Files.size(path);
        assertTrue(before > 16L * 1024 * 1024);
        reopen();
        assertEquals(text, sql.execute("select body from notes limit 1").rows().getFirst().getFirst());
        sql.execute("delete from notes where id>=2");
        assertTrue(db.storage().free() > 4000);
        sql.execute("insert into notes values(42,'reuse')");
        assertEquals(before, Files.size(path));
        sql.execute("vacuum");
        assertTrue(Files.size(path) < before / 10);
        assertEquals(0, db.storage().free());
        reopen();
        assertEquals(3, db.rows("notes").size());
        sql.execute("check database");
    }

    @Test void updateReusesUnchangedPagesAndHandles() throws IOException {
        populate(3000);
        var handle = db.rows("t").getFirst();
        var before = db.storage();
        sql.execute("update t set label='larger' where id=1024");
        assertTrue(db.storage().writes() - before.writes() < before.dataPages().get("t"));
        assertSame(handle, db.rows("t").getFirst());
        db.apply("t", List.of(new Database.Change(handle, null)));
        db.check();
    }

    @Test void migrationBacksUpV3BeforeMutation() throws IOException {
        sql.execute("create table t(a int,b int,primary key(a,b))");
        sql.execute("insert into t values(1,2)");
        sql.execute("create view v as select * from t");
        path = dir.resolve("legacy.nova");
        LegacyFixture.write(path, db);
        byte[] original = Files.readAllBytes(path);
        reopen();
        assertEquals(3, db.storage().version());
        assertEquals(1, sql.execute("select * from v").rows().size());
        assertThrows(IllegalArgumentException.class, () -> sql.execute("insert into t values(1,2)"));
        assertArrayEquals(original, Files.readAllBytes(path));
        sql.execute("insert into t values(3,4)");
        assertArrayEquals(original, Files.readAllBytes(dir.resolve("legacy.nova.v3.bak")));
        reopen();
        assertEquals(4, db.storage().version());
        assertEquals(2, sql.execute("select * from v").rows().size());
        db.check();
    }

    @Test void tornPointerRollsBackBeforeOpen() throws IOException {
        populate(100);
        db.close();
        byte[] original = Files.readAllBytes(path);
        Files.write(dir.resolve("test.nova.rollback"), Arrays.copyOf(original, 2 * Pages.SIZE));
        try (var file = new RandomAccessFile(path.toFile(), "rw")) {
            file.seek(Pages.SIZE + 12);
            file.writeInt(123456);
            file.setLength(file.length() + 321);
        }
        reopen();
        assertArrayEquals(original, Files.readAllBytes(path));
        assertEquals(100, db.rows("t").size());
        db.check();
    }

    @Test void unrelatedRollbackCannotOverwriteDatabase() throws IOException {
        byte[] before = Files.readAllBytes(path);
        db.close();
        var other = dir.resolve("other.nova");
        try (var ignored = Database.open(other)) { }
        Files.write(dir.resolve("test.nova.rollback"), Arrays.copyOf(Files.readAllBytes(other), 2 * Pages.SIZE));
        assertThrows(IOException.class, this::reopen);
        assertArrayEquals(before, Files.readAllBytes(path));
    }

    @Test void corruptLiveHeapDetectedWithoutRepairingIt() throws IOException {
        populate(20);
        int page = getHeap().blocks.getFirst().page();
        db.close();
        byte[] bytes = Files.readAllBytes(path);
        bytes[page * Pages.SIZE + 40] ^= 1;
        Files.write(path, bytes);
        reopen();
        assertThrows(IOException.class, db::check);
        assertThrows(IOException.class, () -> sql.execute("select * from t"));
        assertArrayEquals(bytes, Files.readAllBytes(path));
    }

    private Heap getHeap() throws IOException {
        try (var store = PageStore.open(path)) { return (Heap) store.tables.get("t").rows; }
    }
}
