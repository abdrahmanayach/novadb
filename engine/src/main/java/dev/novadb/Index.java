package dev.novadb;

import java.util.*;

/** Automatic indexes are owned by constraints and cannot be dropped independently. */
public record Index(String name, String table, List<String> columns, boolean unique, boolean automatic) {
    public Index {
        Column.validateName(table);
        if (!automatic) Column.validateName(name);
        columns = List.copyOf(columns);
        if (columns.isEmpty() || new HashSet<>(columns).size() != columns.size())
            throw new IllegalArgumentException("Expected distinct index columns");
        columns.forEach(Column::validateName);
    }

    static List<Index> definitions(Map<String, Table> tables, List<Index> explicit) {
        var result = new ArrayList<Index>();
        tables.forEach((name, table) -> {
            if (!table.keys.primary().isEmpty())
                result.add(new Index(name + ".primary", name, table.keys.primary(), true, true));
            for (var column : table.columns) {
                if (column.unique()) result.add(new Index(name + (column.primary() ? ".primary" : ".unique." + column.name()), name, List.of(column.name()), true, true));
            }
        });
        var names = new HashSet<String>();
        for (var index : explicit) {
            if (!names.add(index.name())) throw new IllegalArgumentException("Index exists: " + index.name());
            var table = tables.get(index.table());
            if (table == null) throw new IllegalArgumentException("Unknown table " + index.table());
            table.indexes(index.columns());
            result.add(index);
        }
        return result;
    }
}
