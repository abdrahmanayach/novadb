package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.Values;

import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

public final class SqlEngine {
    private final Database database;

    public SqlEngine(Database database) {
        this.database = Objects.requireNonNull(database);
    }

    /** Use the same parser for confirmation prompts and execution, including comments. */
    public static String confirmation(String sql) {
        return switch (new Parser(sql).parse()) {
            case Statement.Drop q -> "Drop table " + q.table() + " and all its rows?";
            case Statement.Truncate q -> "Remove every row from " + q.table() + "?";
            case Statement.Delete q -> "Delete " + scope(q.where()) + " from " + q.table() + "?";
            case Statement.Update q -> "Update " + scope(q.where()) + " in " + q.table() + "?";
            default -> null;
        };
    }

    private static String scope(Statement.Condition condition) {
        return condition == null ? "ALL rows" : "matching rows";
    }

    public SqlResult execute(String sql) throws IOException {
        Statement statement = new Parser(sql).parse();
        synchronized (database) {
            return switch (statement) {
                case Statement.Create q -> {
                    database.createTable(q.table(), q.columns().toArray(Column[]::new));
                    yield SqlResult.changed("Table created", 0);
                }
                case Statement.Add q -> {
                    database.addColumn(q.table(), q.column());
                    yield SqlResult.changed("Column added", 0);
                }
                case Statement.Drop q -> {
                    database.dropTable(q.table());
                    yield SqlResult.changed("Table dropped", 0);
                }
                case Statement.Truncate q -> changed(database.truncate(q.table()), "deleted");
                case Statement.Insert q -> insert(q);
                case Statement.Delete q -> modify(q.table(), q.where(), List.of());
                case Statement.Update q -> modify(q.table(), q.where(), q.assignments());
                case Statement.Select q -> select(q);
            };
        }
    }

    private static SqlResult changed(int count, String verb) {
        return SqlResult.changed(count + (count == 1 ? " row " : " rows ") + verb, count);
    }

    private SqlResult insert(Statement.Insert query) throws IOException {
        if (query.fields().isEmpty()) {
            database.insert(query.table(), query.values().toArray());
        } else {
            var schema = database.columns(query.table());
            if (query.fields().size() != query.values().size())
                throw new IllegalArgumentException("Column and value counts differ");
            var values = new Object[schema.size()];
            Arrays.fill(values, Column.Default.VALUE);
            var used = new HashSet<String>();
            for (int i = 0; i < query.fields().size(); i++) {
                String field = query.fields().get(i);
                if (!used.add(field)) throw new IllegalArgumentException("Repeated column " + field);
                values[index(schema, field)] = query.values().get(i);
            }
            database.insert(query.table(), values);
        }
        return changed(1, "inserted");
    }

    private SqlResult modify(String table, Statement.Condition condition,
                             List<Statement.Assignment> assignments) throws IOException {
        var schema = database.columns(table);
        var filter = bindFilter(schema, condition);
        var changes = new ArrayList<Database.Change>();
        var replacements = new HashMap<Integer, Object>();
        for (var assignment : assignments) {
            int field = index(schema, assignment.name());
            if (replacements.containsKey(field))
                throw new IllegalArgumentException("Repeated column " + assignment.name());
            Object value = assignment.value();
            replacements.put(field, value == Column.Default.VALUE ? value : schema.get(field).convert(value));
        }
        for (var row : database.rows(table)) {
            if (!filter.test(row)) continue;
            List<Object> after = null;
            if (!assignments.isEmpty()) {
                after = new ArrayList<>(row);
                replacements.forEach(after::set);
            }
            changes.add(new Database.Change(row, after));
        }
        database.apply(table, changes);
        return changed(changes.size(), assignments.isEmpty() ? "deleted" : "updated");
    }

    private SqlResult select(Statement.Select query) {
        var schema = database.columns(query.table());
        var columns = query.projection().isEmpty() ? schema :
                query.projection().stream().map(n -> schema.get(index(schema, n))).toList();
        var filter = bindFilter(schema, query.where());
        var rows = database.rows(query.table()).stream().filter(filter);
        if (query.order() != null) {
            int key = index(schema, query.order().column());
            Comparator<List<Object>> order = (a, b) -> Values.compare(a.get(key), b.get(key));
            rows = rows.sorted(query.order().descending() ? order.reversed() : order);
        }
        var source = rows.limit(query.limit()).toList();
        if (schema.equals(columns))
            return new SqlResult(columns, source, 0, "", query.table(), source);
        var indexes = columns.stream().map(schema::indexOf).toList();
        var projected = source.stream().map(row -> indexes.stream().map(row::get).toList()).toList();
        return new SqlResult(columns, projected, 0, "", null, List.of());
    }

    private static Predicate<List<Object>> bindFilter(List<Column> schema, Statement.Condition where) {
        if (where == null) return row -> true;
        int key = index(schema, where.column());
        Object value = schema.get(key).convert(where.value());
        return row -> Values.test(row.get(key), where.operator(), value);
    }

    private static int index(List<Column> schema, String name) {
        for (int i = 0; i < schema.size(); i++)
            if (schema.get(i).name().equals(name)) return i;
        throw new IllegalArgumentException("Unknown column: " + name);
    }
}
