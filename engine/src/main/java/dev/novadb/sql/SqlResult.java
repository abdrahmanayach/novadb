package dev.novadb.sql;

import dev.novadb.Column;
import java.util.List;
import java.util.Collections;
import java.util.ArrayList;

/** Source rows are immutable database handles, present only for full-row projections. */
public record SqlResult(List<Column> columns, List<List<Object>> rows, int affectedRows,
                        String message, String table, List<List<Object>> originals) {
    public SqlResult {
        columns = List.copyOf(columns);
        rows = rows.stream().map(row -> Collections.unmodifiableList(new ArrayList<>(row))).toList();
        originals = List.copyOf(originals);
    }

    public static SqlResult changed(String action, int count) {
        return new SqlResult(List.of(), List.of(), count, action, null, List.of());
    }
}
