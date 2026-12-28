package dev.novadb.sql;

import dev.novadb.Column;
import java.math.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.*;
import static dev.novadb.sql.Statement.*;
import static dev.novadb.sql.Functions.*;
import static dev.novadb.Column.Type.*;

/** Bind names and check grouping once, before visiting rows. */
final class Expressions {
    record Slot(String owner, Column column) {}
    record Frame(List<Object> row, List<List<Object>> group) {
        Frame(List<Object> row) { this(row, null); }
    }
    record Bound(Column column, Function<Frame, Object> evaluate) {
        Object get(Frame frame) { return evaluate.apply(frame); }
        boolean matches(Frame frame) { return Boolean.TRUE.equals(truth(get(frame))); }
    }
    record Outer(Expressions scope, Frame frame) {}
    private static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max");
    private static final Set<String> COMPARISONS = Set.of("=", "<>", "!=", "<", ">", "<=", ">=");
    final List<Slot> slots;
    private final Outer outer;
    private final List<Expr> grouping;
    private final BiFunction<Query, Outer, SqlResult> nested;
    private final LocalDateTime now;

    Expressions(List<Slot> slots, Outer outer, List<Expr> grouping,
                BiFunction<Query, Outer, SqlResult> nested, LocalDateTime now) {
        this.slots = slots;
        this.outer = outer;
        this.grouping = grouping;
        this.nested = nested;
        this.now = now;
    }

    static boolean aggregate(Expr expr) {
        if (expr instanceof Cast cast) return aggregate(cast.value());
        return expr instanceof Call call && (AGGREGATES.contains(call.name())
                || call.args().stream().anyMatch(Expressions::aggregate));
    }

    private Expressions ungrouped() {
        return new Expressions(slots, outer, null, nested, now);
    }

    private static Bound computed(Column.Type type, Function<Frame, Object> function) {
        return new Bound(new Column("expr", type == VARCHAR ? TEXT : type), function);
    }

    Bound bind(Expr expr) {
        if (expr == null) return computed(BOOLEAN, f -> true);
        if (grouping != null && grouping.contains(expr)) return ungrouped().bind(expr);
        return switch (expr) {
            case Field field -> field(field);
            case Literal literal -> {
                Object value = literal.value();
                yield computed(value instanceof Boolean ? BOOLEAN : value instanceof Number ? DECIMAL : TEXT,
                        f -> value);
            }
            case Cast cast -> {
                Bound source = bind(cast.value());
                yield new Bound(cast.type(), f -> cast(cast.type(), source.get(f)));
            }
            case Call call -> call(call);
            case Nested query -> computed(TEXT, f -> {
                var result = subquery(query, f);
                if (result.rows().size() > 1) throw new IllegalArgumentException("Expected one scalar row");
                return result.rows().isEmpty() ? null : result.rows().getFirst().getFirst();
            });
        };
    }

    private SqlResult subquery(Nested query, Frame frame) {
        var result = nested.apply(query.query(), new Outer(this, frame));
        if (result.columns().size() != 1) throw new IllegalArgumentException("Expected a single column");
        return result;
    }

    private Bound field(Field field) {
        int found = -1;
        boolean local = false;
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            if (field.owner() != null && !field.owner().equals(slot.owner())) continue;
            local = true;
            if (field.name().equals(slot.column().name())) {
                if (found >= 0) throw new IllegalArgumentException("Ambiguous column " + field.name());
                found = i;
            }
        }
        if (found < 0) {
            if (outer != null && (field.owner() == null || !local)) {
                Bound parent = outer.scope.bind(field);
                return new Bound(parent.column, f -> parent.get(outer.frame));
            }
            if (field.owner() == null && Set.of("current_date", "current_timestamp").contains(field.name()))
                return call(new Call(field.name()));
            throw new IllegalArgumentException("Unknown column " + field.name());
        }
        int index = found;
        Slot slot = slots.get(index);
        if (grouping != null && grouping.stream().noneMatch(e -> e instanceof Field key
                && key.name().equals(field.name()) && (key.owner() == null || key.owner().equals(slot.owner()))))
            throw new IllegalArgumentException("Column must appear in GROUP BY: " + field.name());
        return new Bound(slot.column(), f -> f.row.get(index));
    }

    private Bound call(Call call) {
        String name = call.name();
        var args = call.args();
        if (AGGREGATES.contains(name)) return reduce(call);
        if (call.distinct()) throw new IllegalArgumentException("DISTINCT requires aggregate");
        if (name.equals("exists") && args.size() == 1 && args.getFirst() instanceof Nested sub)
            return computed(BOOLEAN, f -> !nested.apply(sub.query(), new Outer(this, f)).rows().isEmpty());
        if (name.equals("in")) return membership(args);
        var bound = args.stream().map(this::bind).toList();
        if (name.equals("case") || name.equals("coalesce")) {
            boolean conditional = name.equals("case");
            if (bound.isEmpty() || conditional && (bound.size() < 3 || bound.size() % 2 == 0))
                throw new IllegalArgumentException("Invalid arguments to " + name);
            int first = conditional ? 1 : 0;
            while (first < args.size() - 1 && args.get(first) instanceof Literal l && l.value() == null)
                first = Math.min(args.size() - 1, first + (conditional ? 2 : 1));
            return computed(bound.get(first).column.type(), f -> {
                for (int i = 0; i < bound.size() - 1; i++) {
                    if (conditional) {
                        if (bound.get(i++).matches(f)) return bound.get(i).get(f);
                    } else {
                        Object value = bound.get(i).get(f);
                        if (value != null) return value;
                    }
                }
                return bound.getLast().get(f);
            });
        }
        var type = type(name, args.size());
        if (name.equals("and") || name.equals("or")) {
            Boolean decisive = name.equals("or");
            return computed(BOOLEAN, f -> {
                Boolean left = truth(bound.getFirst().get(f));
                if (decisive.equals(left)) return decisive;
                Boolean right = truth(bound.getLast().get(f));
                if (decisive.equals(right)) return decisive;
                if (left == null || right == null) return null;
                return left;
            });
        }
        if (COMPARISONS.contains(name)) {
            Bound left = literal(args.getFirst(), bound.getFirst(), args.getLast(), bound.getLast());
            Bound right = literal(args.getLast(), bound.getLast(), args.getFirst(), bound.getFirst());
            return computed(BOOLEAN, f -> apply(name, Arrays.asList(left.get(f), right.get(f)), now));
        }
        return computed(type, f -> apply(name, bound.stream().map(b -> b.get(f)).toList(), now));
    }

    private Bound literal(Expr expr, Bound value, Expr other, Bound target) {
        if (expr instanceof Literal constant && other instanceof Field) {
            if (numeric(target.column.type()) && constant.value() instanceof Number) return value;
            if (target.column.type() == VARCHAR && constant.value() instanceof String) return value;
            Object converted = target.column.convert(constant.value());
            return new Bound(target.column, f -> converted);
        }
        return value;
    }

    private Bound membership(List<Expr> args) {
        if (args.size() < 2) throw new IllegalArgumentException("Empty IN list");
        var left = bind(args.getFirst());
        var rest = args.subList(1, args.size());
        var values = rest.stream().map(e -> literal(e, bind(e), args.getFirst(), left)).toList();
        return computed(BOOLEAN, f -> {
            Object needle = left.get(f);
            boolean unknown = false;
            List<Object> options = rest.size() == 1 && rest.getFirst() instanceof Nested q
                    ? subquery(q, f).rows().stream().map(List::getFirst).toList()
                    : values.stream().map(b -> b.get(f)).toList();
            for (Object option : options) {
                if (needle == null || option == null) unknown = true;
                else if (compare(needle, option) == 0) return true;
            }
            if (unknown) return null;
            return false;
        });
    }

    private Bound reduce(Call call) {
        if (grouping == null || call.args().size() != 1)
            throw new IllegalArgumentException("Invalid aggregate " + call.name());
        Expr expr = call.args().getFirst();
        if (expr instanceof Field field && field.name().equals("*")) {
            if (!call.name().equals("count") || call.distinct() || field.owner() != null)
                throw new IllegalArgumentException("Expected COUNT(*)");
            return computed(BIGINT, f -> (long) f.group.size());
        }
        Bound arg = ungrouped().bind(expr);
        var type = switch (call.name()) {
            case "count" -> BIGINT;
            case "sum", "avg" -> DECIMAL;
            default -> arg.column.type();
        };
        return computed(type, f -> {
            var seen = call.distinct() ? new HashSet<>() : null;
            long count = 0;
            BigDecimal sum = BigDecimal.ZERO;
            Object best = null;
            for (var row : f.group) {
                Object value = arg.get(new Frame(row));
                if (value == null || seen != null && !seen.add(key(value))) continue;
                count++;
                switch (call.name()) {
                    case "sum", "avg" -> sum = sum.add(decimal(value));
                    case "min" -> { if (best == null || compare(value, best) < 0) best = value; }
                    case "max" -> { if (best == null || compare(value, best) > 0) best = value; }
                }
            }
            if (call.name().equals("count")) return count;
            if (count == 0) return null;
            return switch (call.name()) {
                case "sum" -> sum;
                case "avg" -> sum.divide(BigDecimal.valueOf(count), MathContext.DECIMAL128);
                default -> best;
            };
        });
    }
}
