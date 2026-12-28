package dev.novadb;

import java.util.*;

final class Table {
    final List<Column> columns;
    final List<List<Object>> rows = new ArrayList<>();
    long sequence;

    Table(List<Column> columns) {
        if (columns.isEmpty() || columns.size() > 256)
            throw new IllegalArgumentException("Expected 1 to 256 columns");
        if (columns.stream().filter(Column::primary).count() > 1)
            throw new IllegalArgumentException("Only one primary key is supported");
        var names = new HashSet<String>();
        for (Column column : columns) {
            if (!names.add(column.name()))
                throw new IllegalArgumentException("Duplicate column: " + column.name());
        }
        this.columns = List.copyOf(columns);
    }

    void append(List<?> values) {
        if (values.size() != columns.size())
            throw new IllegalArgumentException("Expected " + columns.size() + " values");
        var row = new ArrayList<Object>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            Column c = columns.get(i);
            Object value = values.get(i);
            if (value == Column.Default.VALUE) value = c.defaultValue();
            if (c.auto() && value == null) value = sequence + 1;
            value = c.convert(value);
            if (value == null && c.required()) throw new IllegalArgumentException(c.name() + " cannot be NULL");
            if (value != null && c.check() != null && !Values.test(value, c.check().operator(), c.check().value()))
                throw new IllegalArgumentException("CHECK failed for " + c.name());
            if (c.auto()) sequence = Math.max(sequence, (Integer) value);
            row.add(value);
        }
        rows.add(Collections.unmodifiableList(row));
    }

    static void validate(Map<String, Table> catalog) {
        var keys = new HashMap<Column.Reference, Set<Object>>();
        for (var entry : catalog.entrySet()) {
            Table table = entry.getValue();
            for (int i = 0; i < table.columns.size(); i++) {
                Column column = table.columns.get(i);
                if (!column.unique()) continue;
                var values = new HashSet<>();
                for (var row : table.rows) {
                    Object value = row.get(i);
                    if (value != null && !values.add(value))
                        throw new IllegalArgumentException("Duplicate value for " + column.name());
                }
                keys.put(new Column.Reference(entry.getKey(), column.name()), values);
            }
        }
        for (Table table : catalog.values()) {
            for (int i = 0; i < table.columns.size(); i++) {
                Column column = table.columns.get(i);
                var ref = column.reference();
                if (ref == null) continue;
                var values = keys.get(ref);
                if (values == null || catalog.get(ref.table()).columns.stream().noneMatch(
                        c -> c.name().equals(ref.column()) && c.type() == column.type()))
                    throw new IllegalArgumentException("Expected a matching unique key at " + ref.table() + "." + ref.column());
                for (var row : table.rows) {
                    if (row.get(i) != null && !values.contains(row.get(i)))
                        throw new IllegalArgumentException("Foreign key violation for " + column.name());
                }
            }
        }
    }
}
