package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Database;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import static dev.novadb.sql.Statement.*;
import static dev.novadb.sql.Expressions.*;

/** One execution context per statement. Nested queries share the statement clock. */
final class Queries {
    private record Relation(List<Slot> slots, List<List<Object>> rows, String editable) {}
    private record Output(List<Object> row, Frame frame) {}
    private record Projection(Column column, Bound value) {}

    private final Database db;
    private final LocalDateTime now = LocalDateTime.now();
    private final Set<String> expanding = new HashSet<>();

    Queries(Database db) { this.db = db; }

    Expressions mutation(String table) {
        return scope(slots(table, db.columns(table)), null, null, Map.of());
    }

    private Expressions scope(List<Slot> slots, Outer outer, List<Expr> group, Map<String, SqlResult> ctes) {
        return new Expressions(slots, outer, group, (q, parent) -> run(q, parent, ctes), now);
    }

    SqlResult run(Query query) {
        return run(query, null, Map.of());
    }

    private SqlResult run(Query query, Outer outer, Map<String, SqlResult> inherited) {
        var ctes = new HashMap<>(inherited);
        var names = new HashSet<String>();
        for (var binding : query.with()) {
            if (!names.add(binding.name())) throw new IllegalArgumentException("Duplicate CTE " + binding.name());
            ctes.put(binding.name(), run(binding.query(), outer, ctes));
        }
        if (query.body() instanceof Select select)
            return select(select, outer, ctes, query.order(), query.offset(), query.limit());
        var combined = combine(query.body(), outer, ctes);
        var rows = combined.rows().stream().map(row -> new Output(row, new Frame(row))).toList();
        var scope = scope(slots(null, combined.columns()), outer, null, ctes);
        return finish(combined.columns(), rows, null, scope, query.order(), query.offset(), query.limit());
    }

    private SqlResult combine(Body body, Outer outer, Map<String, SqlResult> ctes) {
        if (body instanceof Select s) return select(s, outer, ctes, List.of(), 0, Integer.MAX_VALUE);
        var set = (Combine) body;
        var left = combine(set.left(), outer, ctes);
        var right = combine(set.right(), outer, ctes);
        if (left.columns().size() != right.columns().size())
            throw new IllegalArgumentException("Set queries must have the same width");
        var columns = new ArrayList<Column>();
        for (int i = 0; i < left.columns().size(); i++) {
            var a = left.columns().get(i);
            var b = right.columns().get(i);
            int index = i;
            var type = a.type();
            if (type != b.type()) {
                if (Functions.numeric(type) && Functions.numeric(b.type())) type = Column.Type.DECIMAL;
                else if (text(type) && text(b.type())) type = Column.Type.TEXT;
                else if (left.rows().stream().allMatch(row -> row.get(index) == null)) type = b.type();
                else if (right.rows().stream().anyMatch(row -> row.get(index) != null))
                    throw new IllegalArgumentException("Incompatible set column " + (i + 1));
            }
            columns.add(new Column(a.name(), type == Column.Type.VARCHAR ? Column.Type.TEXT : type));
        }
        var rows = new ArrayList<>(left.rows());
        if (set.operation().startsWith("union")) rows.addAll(right.rows());
        else {
            var keys = new HashSet<List<Object>>();
            right.rows().forEach(row -> keys.add(key(row)));
            rows.removeIf(row -> keys.contains(key(row)) == set.operation().equals("except"));
        }
        if (!set.operation().equals("union all")) {
            var seen = new HashSet<List<Object>>();
            rows.removeIf(row -> !seen.add(key(row)));
        }
        rows.replaceAll(row -> {
            var converted = new ArrayList<Object>(row);
            for (int i = 0; i < columns.size(); i++)
                if (columns.get(i).type() == Column.Type.DECIMAL && row.get(i) instanceof Number)
                    converted.set(i, Functions.decimal(row.get(i)));
            return converted;
        });
        return new SqlResult(columns, rows, 0, "", null, List.of());
    }

    private static boolean text(Column.Type type) {
        return type == Column.Type.TEXT || type == Column.Type.VARCHAR;
    }

    private static List<Object> key(List<Object> row) {
        return row.stream().map(Functions::key).toList();
    }

    private static List<Slot> slots(String alias, List<Column> columns) {
        return columns.stream().map(c -> new Slot(alias, c)).toList();
    }

    private Relation source(Source source, Outer outer, Map<String, SqlResult> ctes) {
        if (source == null) return new Relation(List.of(), List.of(List.of()), null);
        SqlResult result;
        String name = source.table();
        if (source.query() != null) result = run(source.query(), outer, ctes);
        else if (ctes.containsKey(name)) result = ctes.get(name);
        else if (db.views().containsKey(name)) {
            if (!expanding.add(name)) throw new IllegalArgumentException("Circular view " + name);
            try {
                if (!(new Parser(db.views().get(name)).parse() instanceof Query query))
                    throw new IllegalArgumentException("Invalid view definition");
                result = run(query);
            } finally {
                expanding.remove(name);
            }
        } else return new Relation(slots(source.alias(), db.columns(name)), db.scan(name), name);
        return new Relation(slots(source.alias(), result.columns()), result.rows(), null);
    }

    private Relation join(Relation left, Join join, Outer outer, Map<String, SqlResult> ctes) {
        Relation right = source(join.source(), outer, ctes);
        if (left.slots.stream().anyMatch(slot -> slot.owner().equals(join.source().alias())))
            throw new IllegalArgumentException("Repeated table alias " + join.source().alias());
        var slots = new ArrayList<>(left.slots);
        slots.addAll(right.slots);
        var on = scope(slots, outer, null, ctes).bind(join.on());
        boolean[] matched = new boolean[right.rows.size()];
        boolean full = join.kind().equals("full");
        var rows = new ArrayList<List<Object>>();
        if ((long) left.rows.size() * right.rows.size() > 10_000_000L)
            throw new IllegalArgumentException("Join exceeds 10 million candidate pairs");
        for (var a : left.rows) {
            boolean found = false;
            int i = 0;
            for (var b : right.rows) {
                var row = concat(a, b);
                if (on.matches(new Frame(row))) {
                    found = matched[i] = true;
                    rows.add(row);
                    if ((long) rows.size() * slots.size() > 4_000_000)
                        throw new IllegalArgumentException("Join exceeds 4 million result cells");
                }
                i++;
            }
            if (!found && (full || join.kind().equals("left")))
                rows.add(concat(a, Collections.nCopies(right.slots.size(), null)));
        }
        if (full || join.kind().equals("right"))
            for (int i = 0; i < matched.length; i++)
                if (!matched[i]) rows.add(concat(Collections.nCopies(left.slots.size(), null), right.rows.get(i)));
        return new Relation(slots, rows, null);
    }

    private static List<Object> concat(List<Object> a, List<Object> b) {
        var result = new ArrayList<Object>(a.size() + b.size());
        result.addAll(a);
        result.addAll(b);
        return result;
    }

    private SqlResult select(Select select, Outer outer, Map<String, SqlResult> ctes,
                             List<Ordering> order, int offset, int limit) {
        Relation input = source(select.source(), outer, ctes);
        for (Join join : select.joins()) input = join(input, join, outer, ctes);
        var base = scope(input.slots, outer, null, ctes);
        var where = base.bind(select.where());
        boolean grouped = !select.group().isEmpty() || select.having() != null
                || select.items().stream().anyMatch(i -> aggregate(i.expression()))
                || order.stream().anyMatch(o -> aggregate(o.expression()));
        var scope = grouped ? scope(input.slots, outer, select.group(), ctes) : base;
        var having = scope.bind(select.having());
        var projection = project(select.items(), scope);
        var columns = projection.stream().map(Projection::column).toList();
        String editable = !grouped && !select.distinct() && input.editable != null
                && columns.equals(db.columns(input.editable))
                && select.items().stream().allMatch(i -> i.alias() == null && i.expression() instanceof Field)
                ? input.editable : null;
        var candidates = input.editable == null ? input.rows
                : AccessPath.rows(db, input.editable, select.source().alias(), select.where());
        var frames = candidates.stream().map(Frame::new).filter(where::matches);
        if (grouped) {
            var keys = select.group().stream().map(base::bind).toList();
            var groups = new LinkedHashMap<List<Object>, List<List<Object>>>();
            if (keys.isEmpty()) groups.put(List.of(), new ArrayList<>());
            frames.forEach(f -> groups.computeIfAbsent(keys.stream().map(k -> Functions.key(k.get(f))).toList(),
                    ignored -> new ArrayList<>()).add(f.row()));
            frames = groups.values().stream().map(rows -> new Frame(rows.isEmpty() ? List.of() : rows.getFirst(), rows));
        }
        var seen = new HashSet<List<Object>>();
        var output = frames.filter(having::matches).map(f -> new Output(editable == null
                ? projection.stream().map(p -> p.value.get(f)).toList() : f.row(), f))
                .filter(o -> !select.distinct() || seen.add(key(o.row)));
        if (order.isEmpty()) output = output.limit((long) offset + limit);
        return finish(columns, output.toList(), editable, scope, order, offset, limit);
    }

    private List<Projection> project(List<Item> items, Expressions scope) {
        var result = new ArrayList<Projection>();
        for (var item : items) {
            Expr expr = item.expression();
            if (expr instanceof Field field && field.name().equals("*")) {
                int start = result.size();
                for (var slot : scope.slots) {
                    if (field.owner() != null && !field.owner().equals(slot.owner())) continue;
                    result.add(new Projection(slot.column(), scope.bind(new Field(slot.owner(), slot.column().name()))));
                }
                if (start == result.size() || item.alias() != null) throw new IllegalArgumentException("Invalid wildcard");
            } else {
                var value = scope.bind(expr);
                String name = item.alias();
                if (name == null && !(expr instanceof Field))
                    name = expr instanceof Call call && call.name().matches("[a-z_][a-z_0-9]*")
                            ? call.name() : "expr_" + (result.size() + 1);
                var c = value.column();
                if (name != null) c = new Column(name, c.type(), c.length(), false, false, false, false, null, null, null);
                result.add(new Projection(c, value));
            }
        }
        return result;
    }

    private SqlResult finish(List<Column> columns, List<Output> rows, String editable,
                             Expressions scope, List<Ordering> order, int offset, int limit) {
        Comparator<Output> comparator = null;
        for (var item : order) {
            Function<Output, Object> get = sortKey(columns, scope, item.expression());
            Comparator<Output> next = (a, b) -> Functions.compare(get.apply(a), get.apply(b));
            if (item.descending()) next = next.reversed();
            comparator = comparator == null ? next : comparator.thenComparing(next);
        }
        var stream = rows.stream();
        if (comparator != null) stream = stream.sorted(comparator);
        var page = stream.skip(offset).limit(limit).toList();
        return new SqlResult(resultTypes(columns, page), page.stream().map(Output::row).toList(), 0, "", editable,
                editable == null ? List.of() : page.stream().map(o -> o.frame.row()).toList());
    }

    // Scalar subqueries and CASE can yield a type only known after evaluation.
    private List<Column> resultTypes(List<Column> columns, List<Output> page) {
        var result = new ArrayList<>(columns);
        for (int i = 0; i < columns.size(); i++) {
            var column = columns.get(i);
            if (column.type() != Column.Type.TEXT) continue;
            for (var output : page) {
                Object value = output.row.get(i);
                if (value == null) continue;
                Column.Type actual = switch (value) {
                    case Integer ignored -> Column.Type.INTEGER;
                    case Long ignored -> Column.Type.BIGINT;
                    case Double ignored -> Column.Type.DOUBLE;
                    case Number ignored -> Column.Type.DECIMAL;
                    case Boolean ignored -> Column.Type.BOOLEAN;
                    case java.time.LocalDate ignored -> Column.Type.DATE;
                    case java.time.LocalDateTime ignored -> Column.Type.DATETIME;
                    case Column.Blob ignored -> Column.Type.BLOB;
                    default -> Column.Type.TEXT;
                };
                if (actual != column.type()) result.set(i, new Column(column.name(), actual));
                break;
            }
        }
        return result;
    }

    private Function<Output, Object> sortKey(List<Column> columns, Expressions scope, Expr expr) {
        if (expr instanceof Field field && field.owner() == null) {
            int index = -1;
            for (int i = 0; i < columns.size(); i++) {
                if (!columns.get(i).name().equals(field.name())) continue;
                if (index >= 0) throw new IllegalArgumentException("Ambiguous sort key " + field.name());
                index = i;
            }
            int position = index;
            if (position >= 0) return row -> row.row.get(position);
        }
        var value = scope.bind(expr);
        return row -> value.get(row.frame);
    }
}
