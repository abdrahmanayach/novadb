package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Keys;
import java.util.List;

sealed interface Statement {
    record CreateIndex(String name, String table, List<String> columns, boolean unique) implements Statement {}
    record DropIndex(String name) implements Statement {}
    enum Maintenance implements Statement { CHECK, VACUUM, INDEXES, STORAGE }
    record Create(String table, List<Column> columns, Keys keys) implements Statement {}
    record Insert(String table, List<String> fields, List<Object> values) implements Statement {}
    record Update(String table, List<Assignment> assignments, Expr where) implements Statement {}
    record Delete(String table, Expr where) implements Statement {}
    record Drop(String table) implements Statement {}
    record Truncate(String table) implements Statement {}
    record Add(String table, Column column) implements Statement {}
    record Alter(String table, String field, String replacement, Column type) implements Statement {}
    record View(String name, String sql) implements Statement {}
    record Assignment(String name, Expr value) {}

    record Query(List<Binding> with, Body body, List<Ordering> order, int limit, int offset)
            implements Statement {}
    record Binding(String name, Query query) {}
    sealed interface Body {}
    record Combine(Body left, String operation, Body right) implements Body {}
    record Select(boolean distinct, List<Item> items, Source source, List<Join> joins,
                  Expr where, List<Expr> group, Expr having) implements Body {}
    record Source(String table, Query query, String alias) {}
    record Join(String kind, Source source, Expr on) {}
    record Item(Expr expression, String alias) {}
    record Ordering(Expr expression, boolean descending) {}

    sealed interface Expr {}
    record Literal(Object value) implements Expr {}
    record Field(String owner, String name) implements Expr {}
    record Call(String name, List<Expr> args, boolean distinct) implements Expr {
        Call(String name, Expr... args) { this(name, List.of(args), false); }
    }
    record Cast(Expr value, Column type) implements Expr {}
    record Nested(Query query) implements Expr {}
}
