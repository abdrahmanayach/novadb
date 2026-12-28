package dev.novadb.sql;

import dev.novadb.*;
import java.math.BigDecimal;
import java.util.*;
import static dev.novadb.sql.Statement.*;

/** Only use bounds implied by the filter. WHERE always tests each candidate again. */
final class AccessPath {
    private record Bound(String op, Object value) {}

    private AccessPath() {}

    static List<List<Object>> rows(Database db, String table, String alias, Expr filter) {
        var bounds = new HashMap<String, Bound>();
        collect(filter, alias, bounds);
        if (bounds.isEmpty()) return db.scan(table);
        var schema = db.columns(table);
        Index best = null;
        var key = List.<Object>of();
        String operator = "=";
        for (var index : db.indexes()) {
            if (!index.table().equals(table)) continue;
            var prefix = new ArrayList<Object>();
            String op = "=";
            for (var name : index.columns()) {
                Bound bound = bounds.get(name);
                if (bound == null || !bound.op.equals("=") && !prefix.isEmpty()) break;
                var column = schema.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
                Object value;
                try {
                    value = column.convert(bound.value);
                    if (bound.value instanceof BigDecimal number
                            && number.compareTo(new BigDecimal(value.toString())) != 0) break;
                } catch (IllegalArgumentException incompatible) { break; }
                prefix.add(value);
                op = bound.op;
                if (!op.equals("=")) break;
            }
            if (prefix.size() > key.size()) {
                key = prefix;
                operator = op;
                best = index;
            }
        }
        return best == null ? db.scan(table) : db.lookup(best, operator, key);
    }

    private static void collect(Expr expr, String alias, Map<String, Bound> bounds) {
        if (!(expr instanceof Call call)) return;
        if (call.name().equals("and")) {
            call.args().forEach(arg -> collect(arg, alias, bounds));
            return;
        }
        if (Set.of("=", "<", "<=", ">", ">=").contains(call.name())
                && call.args().getFirst() instanceof Field field
                && (field.owner() == null || field.owner().equals(alias))
                && call.args().getLast() instanceof Literal literal && literal.value() != null) {
            if (call.name().equals("=") || !bounds.containsKey(field.name()))
                bounds.put(field.name(), new Bound(call.name(), literal.value()));
        }
    }
}
