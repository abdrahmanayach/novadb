package dev.novadb.sql;

import dev.novadb.Column;
import java.util.List;

sealed interface Statement {
    record Create(String table, List<Column> columns) implements Statement {}
    record Insert(String table, List<String> fields, List<Object> values) implements Statement {}
    record Select(String table, List<String> projection, Condition where,
                  Ordering order, int limit) implements Statement {}
    record Update(String table, List<Assignment> assignments, Condition where) implements Statement {}
    record Delete(String table, Condition where) implements Statement {}
    record Drop(String table) implements Statement {}
    record Truncate(String table) implements Statement {}
    record Add(String table, Column column) implements Statement {}

    record Assignment(String name, Object value) {}
    record Ordering(String column, boolean descending) {}
    record Condition(String column, String operator, Object value) {}
}
