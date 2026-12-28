package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.sql.Expressions.Frame;

import java.io.IOException;
import java.util.*;

public final class SqlEngine {
    private final Database database;

    public SqlEngine(Database database) {
        this.database = Objects.requireNonNull(database);
    }

    /** Use the same parser for confirmation prompts and execution, including comments. */
    public static String confirmation(String sql) {
        return switch (new Parser(sql).parse()) {
            case Statement.DropIndex q -> "Drop index " + q.name() + "?";
            case Statement.Maintenance.VACUUM -> "Compact the database and reclaim unused pages?";
            case Statement.Alter q when q.replacement() == null ->
                    "Drop column " + q.field() + " from " + q.table() + " and discard its values?";
            case Statement.Alter q -> "Alter the structure of " + q.table() + "?";
            case Statement.View q when q.sql() == null -> "Drop view " + q.name() + "?";
            case Statement.Drop q -> "Drop table " + q.table() + " and all its rows?";
            case Statement.Truncate q -> "Remove every row from " + q.table() + "?";
            case Statement.Delete q -> "Delete " + scope(q.where()) + " from " + q.table() + "?";
            case Statement.Update q -> "Update " + scope(q.where()) + " in " + q.table() + "?";
            default -> null;
        };
    }

    private static String scope(Statement.Expr condition) {
        return condition == null ? "ALL rows" : "matching rows";
    }

    public SqlResult execute(String sql) throws IOException {
        Statement statement = new Parser(sql).parse();
        try {
            synchronized (database) {
                return execute(statement);
            }
        } catch (java.io.UncheckedIOException invalid) {
            throw invalid.getCause();
        } catch (ArithmeticException | java.time.DateTimeException invalid) {
            throw new IllegalArgumentException("Invalid SQL value: " + invalid.getMessage(), invalid);
        }
    }

    private SqlResult execute(Statement statement) throws IOException {
        return switch (statement) {
            case Statement.CreateIndex q -> {
                database.createIndex(q.name(), q.table(), q.columns(), q.unique());
                yield SqlResult.changed("Index created", 0);
            }
            case Statement.DropIndex q -> {
                database.dropIndex(q.name());
                yield SqlResult.changed("Index dropped", 0);
            }
            case Statement.Maintenance action -> maintenance(action);
            case Statement.Create q -> {
                database.createTable(q.table(), q.columns(), q.keys());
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
            case Statement.Query q -> new Queries(database).run(q);
            case Statement.Alter q -> {
                database.alter(q.table(), q.field(), q.replacement(), q.type());
                yield SqlResult.changed("Table altered", 0);
            }
            case Statement.View q -> {
                if (q.sql() == null) {
                    database.dropView(q.name());
                    yield SqlResult.changed("View dropped", 0);
                }
                var result = new Queries(database).run((Statement.Query) new Parser(q.sql()).parse());
                if (result.columns().stream().map(Column::name).distinct().count() != result.columns().size())
                    throw new IllegalArgumentException("Use unique column aliases in views");
                database.createView(q.name(), q.sql());
                yield SqlResult.changed("View created", 0);
            }
        };
    }

    private SqlResult maintenance(Statement.Maintenance action) throws IOException {
        return switch (action) {
            case CHECK -> {
                database.check();
                yield SqlResult.changed("Database integrity check passed", 0);
            }
            case VACUUM -> {
                database.vacuum();
                yield SqlResult.changed("Database compacted", 0);
            }
            case INDEXES -> {
                var stats = database.storage();
                var rows = new ArrayList<List<Object>>();
                for (var index : database.indexes())
                    rows.add(List.of(index.name(), index.table(), String.join(", ", index.columns()),
                            index.unique(), index.automatic(), stats.indexPages().getOrDefault(index.name(), 0)));
                yield new SqlResult(List.of(new Column("index_name", Column.Type.TEXT),
                        new Column("table_name", Column.Type.TEXT), new Column("columns", Column.Type.TEXT),
                        new Column("is_unique", Column.Type.BOOLEAN), new Column("automatic", Column.Type.BOOLEAN),
                        new Column("pages", Column.Type.INTEGER)), rows, 0, "", null, List.of());
            }
            case STORAGE -> {
                var stats = database.storage();
                var rows = new ArrayList<List<Object>>();
                rows.add(List.of("Database format", (long) stats.version()));
                rows.add(List.of("File bytes", stats.bytes()));
                rows.add(List.of("Total pages", (long) stats.pages()));
                rows.add(List.of("Free pages", (long) stats.free()));
                rows.add(List.of("Cache capacity (pages)", (long) stats.capacity()));
                rows.add(List.of("Page reads", stats.reads()));
                rows.add(List.of("Cache hits", stats.hits()));
                rows.add(List.of("Page writes", stats.writes()));
                for (var name : database.tableNames()) {
                    rows.add(List.of(name + " rows", stats.rows().get(name).longValue()));
                    rows.add(List.of(name + " data pages", stats.dataPages().getOrDefault(name, 0).longValue()));
                }
                yield new SqlResult(List.of(new Column("metric", Column.Type.TEXT),
                        new Column("value", Column.Type.BIGINT)), rows, 0, "", null, List.of());
            }
        };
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

    private SqlResult modify(String table, Statement.Expr condition,
                             List<Statement.Assignment> assignments) throws IOException {
        var schema = database.columns(table);
        var scope = new Queries(database).mutation(table);
        var filter = scope.bind(condition);
        var changes = new ArrayList<Database.Change>();
        var replacements = new HashMap<Integer, Expressions.Bound>();
        for (var assignment : assignments) {
            int field = index(schema, assignment.name());
            if (replacements.containsKey(field))
                throw new IllegalArgumentException("Repeated column " + assignment.name());
            if (assignment.value() instanceof Statement.Literal literal && literal.value() != Column.Default.VALUE)
                schema.get(field).convert(literal.value());
            replacements.put(field, scope.bind(assignment.value()));
        }
        for (var row : AccessPath.rows(database, table, table, condition)) {
            var frame = new Frame(row);
            if (!filter.matches(frame)) continue;
            List<Object> after = null;
            if (!assignments.isEmpty()) {
                after = new ArrayList<>(row);
                for (var edit : replacements.entrySet()) after.set(edit.getKey(), edit.getValue().get(frame));
            }
            changes.add(new Database.Change(row, after));
        }
        database.apply(table, changes);
        return changed(changes.size(), assignments.isEmpty() ? "deleted" : "updated");
    }

    private static int index(List<Column> schema, String name) {
        for (int i = 0; i < schema.size(); i++)
            if (schema.get(i).name().equals(name)) return i;
        throw new IllegalArgumentException("Unknown column: " + name);
    }
}
