package dev.novadb;

import java.util.*;

/** Build replacement tables without mutating any live schema or row. */
record SchemaChange(String table, String field, String replacement, Column type) {
    Map<String, Table> apply(Map<String, Table> tables) {
        Table source = tables.get(table);
        if (field != null) {
            int index = source.index(field);
            Column old = source.columns.get(index);
            if (replacement == null && (old.primary() || source.keys.primary().contains(field)))
                throw new IllegalArgumentException("Cannot drop primary key");
        }
        var result = new LinkedHashMap<String, Table>();
        tables.forEach((name, original) -> {
            boolean target = table.equals(name);
            var columns = new ArrayList<Column>();
            var indexes = new ArrayList<Integer>();
            for (int i = 0; i < original.columns.size(); i++) {
                Column c = original.columns.get(i);
                boolean selected = target && c.name().equals(field);
                if (selected && replacement == null) continue;
                var ref = c.reference();
                if (ref != null) ref = new Column.Reference(renameTable(ref.table()), rename(ref.table(), ref.column()));
                var format = selected && type != null ? type : c;
                var check = c.check();
                Object fallback = c.defaultValue();
                if (selected && type != null) {
                    fallback = convert(fallback);
                    if (check != null) check = new Column.Check(check.operator(), convert(check.value()));
                }
                columns.add(new Column(rename(name, c.name()), format.type(), format.length(), c.required(),
                        c.unique(), c.primary(), c.auto(), fallback, ref, check));
                indexes.add(i);
            }
            var keys = new Keys(fields(name, original.keys.primary()), original.keys.foreign().stream()
                    .map(fk -> new Keys.Foreign(fields(name, fk.local()), renameTable(fk.parent()),
                            fields(fk.parent(), fk.remote()), fk.update(), fk.delete())).toList());
            var next = new Table(columns, keys);
            next.sequence = original.sequence;
            if (target) {
                for (var row : original.rows) {
                    var values = new ArrayList<Object>();
                    for (int i = 0; i < columns.size(); i++)
                        values.add(columns.get(i).name().equals(field) && type != null
                                ? convert(row.get(indexes.get(i))) : row.get(indexes.get(i)));
                    next.append(values);
                }
            } else next.rows.addAll(original.rows);
            result.put(renameTable(name), next);
        });
        return result;
    }

    private Object convert(Object value) {
        if (value == null) return value;
        if (value instanceof Number && switch (type.type()) {
            case INTEGER, BIGINT, DECIMAL, DOUBLE -> true;
            default -> false;
        }) return type.convert(value);
        return type.parse(value.toString());
    }

    private String renameTable(String name) {
        return field == null && table.equals(name) ? replacement : name;
    }

    private String rename(String owner, String name) {
        if (!table.equals(owner) || !name.equals(field)) return name;
        if (replacement == null) throw new IllegalArgumentException("Column is used by a key");
        return replacement;
    }

    private List<String> fields(String owner, List<String> names) {
        return names.stream().map(name -> rename(owner, name)).toList();
    }
}
