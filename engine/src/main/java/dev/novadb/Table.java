package dev.novadb;

import java.util.*;

final class Table {
    final List<Column> columns;
    final List<List<Object>> rows;
    long sequence;

    final Keys keys;

    Table(List<Column> columns) {
        this(columns, Keys.EMPTY);
    }

    Table(List<Column> columns, Keys keys) {
        this(columns, keys, new ArrayList<>());
    }

    Table(List<Column> columns, Keys keys, List<List<Object>> rows) {
        this.rows = rows;
        this.keys = keys;
        if (columns.isEmpty() || columns.size() > 256)
            throw new IllegalArgumentException("Expected 1 to 256 columns");
        if (columns.stream().filter(Column::primary).count() + (keys.primary().isEmpty() ? 0 : 1) > 1)
            throw new IllegalArgumentException("Multiple primary keys");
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

    int index(String field) {
        for (int i = 0; i < columns.size(); i++)
            if (columns.get(i).name().equals(field)) return i;
        throw new IllegalArgumentException("Unknown key column " + field);
    }

    List<Integer> indexes(List<String> fields) {
        return fields.stream().map(this::index).toList();
    }

    static List<Object> tuple(List<?> row, List<Integer> indexes) {
        return indexes.stream().<Object>map(row::get).toList();
    }

    private Set<List<Object>> primaryValues() {
        var fields = indexes(keys.primary());
        var seen = new HashSet<List<Object>>();
        if (!fields.isEmpty()) {
            for (var row : rows) {
                var key = tuple(row, fields);
                if (key.contains(null) || !seen.add(key))
                    throw new IllegalArgumentException("NULL or duplicate primary key");
            }
        }
        return seen;
    }

    static void validate(Map<String, Table> catalog) {
        var primary = new HashMap<String, Set<List<Object>>>();
        catalog.forEach((name, table) -> primary.put(name, table.primaryValues()));
        var keys = new HashMap<Column.Reference, Set<Object>>();
        for (var entry : catalog.entrySet()) {
            Table table = entry.getValue();
            for (int i = 0; i < table.columns.size(); i++) {
                Column column = table.columns.get(i);
                if (!column.unique() && !table.keys.primary().equals(List.of(column.name()))) continue;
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
            for (var fk : table.keys.foreign()) {
                Table parent = catalog.get(fk.parent());
                if (parent == null) throw new IllegalArgumentException("Unknown parent " + fk.parent());
                var local = table.indexes(fk.local());
                var remote = parent.indexes(fk.remote());
                for (int i = 0; i < local.size(); i++)
                    if (table.columns.get(local.get(i)).type() != parent.columns.get(remote.get(i)).type())
                        throw new IllegalArgumentException("Foreign key types differ");
                var values = primary.get(fk.parent());
                if (!parent.keys.primary().equals(fk.remote())) {
                    if (remote.size() != 1 || !parent.columns.get(remote.getFirst()).unique())
                        throw new IllegalArgumentException("Expected a unique parent key");
                    values = new HashSet<>();
                    for (var row : parent.rows) values.add(tuple(row, remote));
                }
                for (var row : table.rows) {
                    var value = tuple(row, local);
                    if (!value.contains(null) && !values.contains(value))
                        throw new IllegalArgumentException("Foreign key violation referencing " + fk.parent());
                }
            }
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
