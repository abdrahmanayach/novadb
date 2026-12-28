package dev.novadb;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

public final class LegacyFixture {
    private LegacyFixture() {}

    public static void write(Path file, Database source) throws IOException {
        var tables = new LinkedHashMap<String, Table>();
        for (String name : source.tableNames()) {
            var table = new Table(source.columns(name), source.keys(name));
            source.rows(name).forEach(table::append);
            tables.put(name, table);
        }
        Snapshot.write(file, tables, source.views());
    }
}
