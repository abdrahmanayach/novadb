package dev.novadb.sql;

import dev.novadb.Column;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static dev.novadb.sql.Lexer.Kind.*;

final class Parser {
    private static final Set<String> OPERATORS = Set.of("=", "<>", "!=", "<", "<=", ">", ">=");
    private final Lexer lexer;
    private Lexer.Token current;

    Parser(String sql) {
        lexer = new Lexer(sql);
        current = lexer.next();
    }

    Statement parse() {
        Statement statement;
        if (take("create")) {
            expect("table");
            String table = name();
            expect("(");
            statement = new Statement.Create(table, list(this::column));
            expect(")");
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
            expect("table");
            statement = new Statement.Drop(name());
        } else if (take("truncate")) {
            expect("table");
            statement = new Statement.Truncate(name());
        } else if (take("alter")) {
            expect("table");
            String table = name();
            expect("add");
            take("column");
            statement = new Statement.Add(table, column());
        } else if (take("select")) {
            statement = select();
        } else {
            throw error("Expected a supported SQL statement");
        }
        take(";");
        if (current.kind() != END) throw error("Expected end of statement");
        return statement;
    }

    private Statement.Select select() {
        List<String> projection = take("*") ? List.of() : list(this::name);
        expect("from");
        String table = name();
        Statement.Condition where = where();
        Statement.Ordering order = null;
        if (take("order")) {
            expect("by");
            String field = name();
            boolean descending = take("desc");
            if (!descending) take("asc");
            order = new Statement.Ordering(field, descending);
        }
        int limit = take("limit") ? integer(false) : Integer.MAX_VALUE;
        return new Statement.Select(table, projection, where, order, limit);
    }

    private Statement.Assignment assignment() {
        String field = name();
        expect("=");
        return new Statement.Assignment(field, value());
    }

    private String operator() {
        if (current.kind() != SYMBOL || !OPERATORS.contains(current.text()))
            throw error("Expected comparison operator");
        return advance();
    }

    private Statement.Condition where() {
        if (!take("where")) return null;
        String field = name();
        if (take("is")) {
            boolean negative = take("not");
            expect("null");
            return new Statement.Condition(field, negative ? "is not null" : "is null", null);
        }
        return new Statement.Condition(field, operator(), literal());
    }

    private Column column() {
        String field = name();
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
                    String table = name();
                    expect("(");
                    reference = new Column.Reference(table, name());
                    expect(")");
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
        return new Column(field, type, length, required, unique, primary, auto, fallback, reference, check);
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
        current = lexer.next();
        return text;
    }

    private IllegalArgumentException error(String message) {
        return lexer.error(current.offset(), message);
    }
}
