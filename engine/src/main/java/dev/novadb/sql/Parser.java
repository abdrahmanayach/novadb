package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Keys;
import static dev.novadb.sql.Statement.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static dev.novadb.sql.Lexer.Kind.*;

final class Parser {
    private static final Set<String> OPERATORS = Set.of("=", "<>", "!=", "<", "<=", ">", ">=");
    private final Lexer lexer;
    private Lexer.Token current, next;
    private final String sql;
    private final List<Keys.Foreign> foreign = new ArrayList<>();

    Parser(String sql) {
        this.sql = sql;
        lexer = new Lexer(sql);
        current = lexer.next();
    }

    Statement parse() {
        Statement statement;
        if (take("check")) {
            expect("database");
            statement = Maintenance.CHECK;
        } else if (take("vacuum")) {
            statement = Maintenance.VACUUM;
        } else if (take("show")) {
            if (take("indexes")) statement = Maintenance.INDEXES;
            else {
                expect("storage");
                statement = Maintenance.STORAGE;
            }
        } else if (take("create")) {
            statement = create();
        } else if (take("insert")) {
            expect("into");
            String table = name();
            List<String> fields = List.of();
            if (take("(")) {
                fields = list(this::name);
                expect(")");
            }
            expect("values");
            expect("(");
            statement = new Statement.Insert(table, fields, list(this::value));
            expect(")");
        } else if (take("update")) {
            String table = name();
            expect("set");
            statement = new Statement.Update(table, list(this::assignment), where());
        } else if (take("delete")) {
            expect("from");
            statement = new Statement.Delete(name(), where());
        } else if (take("drop")) {
            if (take("index")) statement = new DropIndex(name());
            else if (take("view")) statement = new View(name(), null);
            else {
                expect("table");
                statement = new Statement.Drop(name());
            }
        } else if (take("truncate")) {
            expect("table");
            statement = new Statement.Truncate(name());
        } else if (take("alter")) {
            statement = alter();
        } else if (at("select") || at("with")) {
            statement = query();
        } else {
            throw error("Expected a supported SQL statement");
        }
        take(";");
        if (current.kind() != END) throw error("Expected end of statement");
        return statement;
    }

    private Statement create() {
        if (at("unique") || at("index")) {
            boolean unique = take("unique");
            expect("index");
            String index = name();
            expect("on");
            return new CreateIndex(index, name(), names(), unique);
        }
        if (take("view")) {
            String view = name();
            expect("as");
            int start = current.offset();
            query();
            return new View(view, sql.substring(start, current.offset()).strip());
        }
        expect("table");
        String table = name();
        expect("(");
        var columns = new ArrayList<Column>();
        List<String> primary = List.of();
        do {
            if (at("primary") && follows("key")) {
                advance();
                expect("key");
                if (!primary.isEmpty()) throw error("Repeated primary key");
                primary = names();
            } else if (at("foreign") && follows("key")) {
                advance();
                expect("key");
                var local = names();
                expect("references");
                foreign.add(reference(local));
            } else {
                columns.add(column());
            }
        } while (take(","));
        expect(")");
        return new Create(table, List.copyOf(columns), new Keys(primary, foreign));
    }

    private List<String> names() {
        expect("(");
        var fields = list(this::name);
        expect(")");
        return fields;
    }

    private Keys.Foreign reference(List<String> local) {
        String parent = name();
        var remote = names();
        var actions = new java.util.HashSet<String>();
        while (take("on")) {
            String action = name();
            if (!(action.equals("update") || action.equals("delete")) || !actions.add(action))
                throw error("Expected one ON UPDATE or ON DELETE");
            expect("cascade");
        }
        return new Keys.Foreign(local, parent, remote, actions.contains("update"), actions.contains("delete"));
    }

    private Statement alter() {
        expect("table");
        String table = name();
        if (take("add")) {
            take("column");
            Column column = column();
            if (!foreign.isEmpty()) throw error("Define cascading keys at table creation");
            return new Add(table, column);
        }
        if (take("rename")) {
            if (take("to")) return new Alter(table, null, name(), null);
            take("column");
            String field = name();
            expect("to");
            return new Alter(table, field, name(), null);
        }
        if (take("drop")) {
            take("column");
            return new Alter(table, name(), null, null);
        }
        boolean modify = take("modify");
        if (!modify) expect("alter");
        take("column");
        String field = name();
        if (!modify) expect("type");
        return new Alter(table, field, field, type(field));
    }

    private Query query() {
        List<Binding> bindings = take("with") ? list(() -> {
            String name = name();
            expect("as");
            expect("(");
            Query nested = query();
            expect(")");
            return new Binding(name, nested);
        }) : List.of();
        Body body = intersection();
        while (at("union") || at("except")) {
            String op = advance();
            if (op.equals("union") && take("all")) op = "union all";
            body = new Combine(body, op, intersection());
        }
        List<Ordering> order = List.of();
        if (take("order")) {
            expect("by");
            order = list(() -> {
                Expr key = expression();
                boolean desc = take("desc");
                if (!desc) take("asc");
                return new Ordering(key, desc);
            });
        }
        int limit = take("limit") ? integer(false) : Integer.MAX_VALUE;
        int offset = take("offset") ? integer(false) : 0;
        return new Query(bindings, body, order, limit, offset);
    }

    private Body intersection() {
        Body body = select();
        while (take("intersect")) body = new Combine(body, "intersect", select());
        return body;
    }

    private Select select() {
        expect("select");
        boolean distinct = take("distinct");
        var items = list(() -> new Item(expression(), alias()));
        Source source = take("from") ? source() : null;
        var joins = new ArrayList<Join>();
        while (source != null && (at("join") || at("inner") || at("left") || at("right")
                || at("full") || at("cross"))) {
            String kind = at("join") ? "inner" : advance();
            if (!kind.equals("cross") && !kind.equals("inner")) take("outer");
            expect("join");
            Source right = source();
            Expr on = null;
            if (!kind.equals("cross")) {
                expect("on");
                on = expression();
            }
            joins.add(new Join(kind, right, on));
        }
        Expr filter = where();
        List<Expr> group = List.of();
        if (take("group")) {
            expect("by");
            group = list(this::expression);
        }
        return new Select(distinct, items, source, joins, filter, group, take("having") ? expression() : null);
    }

    private static final Set<String> CLAUSES = Set.of("from", "where", "order", "group", "having",
            "limit", "offset", "union", "intersect", "except", "inner", "join", "left", "right",
            "full", "cross", "on", "select", "update", "delete", "insert", "drop", "alter", "create");

    private String alias() {
        return take("as") || current.kind() == WORD && !CLAUSES.contains(current.text()) ? name() : null;
    }

    private Source source() {
        if (take("(")) {
            Query nested = query();
            expect(")");
            String alias = alias();
            if (alias == null) throw error("Derived table requires alias");
            return new Source(null, nested, alias);
        }
        String table = name();
        String alias = alias();
        return new Source(table, null, alias == null ? table : alias);
    }

    private Expr where() {
        return take("where") ? expression() : null;
    }

    private Expr expression() {
        Expr result = conjunction();
        while (take("or")) result = new Call("or", result, conjunction());
        return result;
    }

    private Expr conjunction() {
        Expr result = predicate();
        while (take("and")) result = new Call("and", result, predicate());
        return result;
    }

    private Expr predicate() {
        if (take("not")) return new Call("not", predicate());
        Expr left = sum();
        if (current.kind() == SYMBOL && OPERATORS.contains(current.text()))
            return new Call(advance(), left, sum());
        if (take("is")) {
            boolean negative = take("not");
            expect("null");
            return new Call(negative ? "is not null" : "is null", left);
        }
        boolean negative = take("not");
        Expr result;
        if (take("between")) {
            Expr low = sum();
            expect("and");
            result = new Call("and", new Call(">=", left, low), new Call("<=", left, sum()));
        } else if (take("like")) {
            result = new Call("like", left, sum());
        } else if (take("in")) {
            expect("(");
            var args = new ArrayList<Expr>();
            args.add(left);
            if (at("select") || at("with")) args.add(new Nested(query()));
            else args.addAll(list(this::expression));
            expect(")");
            result = new Call("in", args, false);
        } else {
            if (negative) throw error("Expected BETWEEN, LIKE or IN");
            return left;
        }
        return negative ? new Call("not", result) : result;
    }

    private Expr sum() {
        Expr value = product();
        while (at("+") || at("-")) value = new Call(advance(), value, product());
        return value;
    }

    private Expr product() {
        Expr value = atom();
        while (at("*") || at("/") || at("%")) value = new Call(advance(), value, atom());
        return value;
    }

    private Expr atom() {
        if (take("(")) {
            Expr value = at("select") || at("with") ? new Nested(query()) : expression();
            expect(")");
            return value;
        }
        if (take("-")) return new Call("negate", atom());
        if (take("+")) return atom();
        if (take("*")) return new Field(null, "*");
        if (current.kind() == NUMBER || current.kind() == STRING || at("true") || at("false") || at("null"))
            return new Literal(literal());
        if (at("case") && follows("when")) {
            advance();
            var args = new ArrayList<Expr>();
            while (take("when")) {
                args.add(expression());
                expect("then");
                args.add(expression());
            }
            args.add(take("else") ? expression() : new Literal(null));
            expect("end");
            return new Call("case", args, false);
        }
        String word = name();
        if (take(".")) return new Field(word, take("*") ? "*" : name());
        if (!take("(")) return new Field(null, word);
        if (word.equals("cast")) {
            Expr arg = expression();
            expect("as");
            Column type = type("cast");
            expect(")");
            return new Cast(arg, type);
        }
        if (word.equals("exists")) {
            Query query = query();
            expect(")");
            return new Call("exists", new Nested(query));
        }
        if (take(")")) return new Call(word);
        boolean distinct = take("distinct");
        var args = list(this::expression);
        expect(")");
        return new Call(word, args, distinct);
    }

    private boolean at(String text) {
        return (current.kind() == WORD || current.kind() == SYMBOL) && current.text().equals(text);
    }

    private boolean follows(String word) {
        if (next == null) next = lexer.next();
        return next.kind() == WORD && next.text().equals(word);
    }

    private Statement.Assignment assignment() {
        String field = name();
        expect("=");
        return new Statement.Assignment(field, take("default") ? new Literal(Column.Default.VALUE) : expression());
    }

    private String operator() {
        if (current.kind() != SYMBOL || !OPERATORS.contains(current.text()))
            throw error("Expected comparison operator");
        return advance();
    }

    private Column type(String field) {
        Column.Type type;
        try {
            type = take("int") ? Column.Type.INTEGER :
                    Column.Type.valueOf(name().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw error("Unknown column type");
        }
        int length = 0;
        if (type == Column.Type.VARCHAR) {
            expect("(");
            length = integer(false);
            expect(")");
        }
        return new Column(field, type, length, false, false, false, false, null, null, null);
    }

    private Column column() {
        String field = name();
        Column definition = type(field);
        boolean required = false, primary = false, unique = false, auto = false;
        Object fallback = null;
        Column.Reference reference = null;
        Column.Check check = null;
        var seen = new java.util.HashSet<String>();
        while (current.kind() == WORD) {
            String option = advance();
            if (!seen.add(option)) throw error("Repeated constraint " + option);
            switch (option) {
                case "primary" -> { expect("key"); primary = true; }
                case "autoincrement" -> auto = true;
                case "unique" -> unique = true;
                case "not" -> { expect("null"); required = true; }
                case "default" -> fallback = literal();
                case "references" -> {
                    var key = reference(List.of(field));
                    if (key.update() || key.delete()) foreign.add(key);
                    else reference = new Column.Reference(key.parent(), key.remote().getFirst());
                }
                case "check" -> {
                    expect("(");
                    expect(field);
                    check = new Column.Check(operator(), literal());
                    expect(")");
                }
                default -> throw error("Unknown constraint " + option);
            }
        }
        return new Column(field, definition.type(), definition.length(), required, unique, primary, auto, fallback, reference, check);
    }

    private Object value() {
        return take("default") ? Column.Default.VALUE : literal();
    }

    private Object literal() {
        if (current.kind() == STRING) return advance();
        if (take("null")) return null;
        if (take("true")) return true;
        if (take("false")) return false;
        boolean negative = take("-");
        if (current.kind() != NUMBER) throw error("Expected a literal");
        return new java.math.BigDecimal((negative ? "-" : "") + advance());
    }

    private int integer(boolean negative) {
        if (current.kind() != NUMBER) throw error("Expected integer");
        try {
            int value = Integer.parseInt((negative ? "-" : "") + current.text());
            advance();
            return value;
        } catch (NumberFormatException overflow) {
            throw error("Integer outside signed 32-bit range");
        }
    }

    private <T> List<T> list(Supplier<T> parseItem) {
        var items = new ArrayList<T>();
        do {
            items.add(parseItem.get());
        } while (take(","));
        return java.util.Collections.unmodifiableList(items);
    }

    private String name() {
        if (current.kind() != WORD || current.text().length() > 63) {
            throw error("Expected identifier of up to 63 characters");
        }
        return advance();
    }

    private boolean take(String text) {
        if (current.kind() != WORD && current.kind() != SYMBOL) return false;
        if (!current.text().equals(text)) return false;
        advance();
        return true;
    }

    private void expect(String text) {
        if (!take(text)) throw error("Expected " + text);
    }

    private String advance() {
        String text = current.text();
        current = next == null ? lexer.next() : next;
        next = null;
        return text;
    }

    private IllegalArgumentException error(String message) {
        return lexer.error(current.offset(), message);
    }
}
