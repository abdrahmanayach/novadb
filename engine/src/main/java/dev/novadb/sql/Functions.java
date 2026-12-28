package dev.novadb.sql;

import dev.novadb.Column;
import dev.novadb.Values;
import java.math.*;
import java.time.*;
import java.util.*;
import static dev.novadb.Column.Type.*;

final class Functions {
    private Functions() {}

    static BigDecimal decimal(Object value) {
        if (!(value instanceof Number)) throw new IllegalArgumentException("Expected number");
        return new BigDecimal(value.toString());
    }

    static Object key(Object value) {
        return value instanceof Number ? decimal(value).stripTrailingZeros() : value;
    }

    static int compare(Object a, Object b) {
        if (a instanceof Number && b instanceof Number) return decimal(a).compareTo(decimal(b));
        if (a != null && b != null && a.getClass() != b.getClass())
            throw new IllegalArgumentException("Incompatible comparison types");
        return Values.compare(a, b);
    }

    static Boolean truth(Object value) {
        if (value == null || value instanceof Boolean) return (Boolean) value;
        throw new IllegalArgumentException("Expected a boolean expression");
    }

    static Object cast(Column column, Object value) {
        if (value == null) return null;
        if (value instanceof Number && numeric(column.type())) return column.convert(value);
        return column.parse(value.toString());
    }

    static boolean numeric(Column.Type type) {
        return type == INTEGER || type == BIGINT || type == DECIMAL || type == DOUBLE;
    }

    static Column.Type type(String name, int size) {
        int arity = switch (name) {
            case "current_date", "current_timestamp", "now" -> 0;
            case "abs", "ceil", "floor", "sqrt", "negate", "upper", "lower", "length", "trim",
                    "year", "month", "day", "date", "not", "is null", "is not null" -> 1;
            case "round" -> size == 2 ? 2 : 1;
            case "substr", "substring" -> size == 3 ? 3 : 2;
            case "concat", "coalesce" -> Math.max(1, size);
            default -> 2;
        };
        if (arity != size) throw new IllegalArgumentException(name + " expects " + arity + " arguments");
        return switch (name) {
            case "upper", "lower", "trim", "concat", "substr", "substring" -> TEXT;
            case "length", "year", "month", "day" -> INTEGER;
            case "current_date", "date", "date_add" -> DATE;
            case "now", "current_timestamp" -> DATETIME;
            case "=", "<>", "!=", "<", "<=", ">", ">=", "like", "and", "or", "not",
                    "is null", "is not null" -> BOOLEAN;
            case "+", "-", "*", "/", "%", "negate", "abs", "round", "ceil", "floor", "sqrt" -> DECIMAL;
            default -> throw new IllegalArgumentException("Unknown function " + name);
        };
    }

    static Object apply(String name, List<Object> args, LocalDateTime now) {
        Object a = args.isEmpty() ? null : args.getFirst();
        Object b = args.size() < 2 ? null : args.get(1);
        if (name.equals("is null")) return a == null;
        if (name.equals("is not null")) return a != null;
        if (args.contains(null)) return null;
        return switch (name) {
            case "not" -> !truth(a);
            case "=" -> compare(a, b) == 0;
            case "!=", "<>" -> compare(a, b) != 0;
            case "<" -> compare(a, b) < 0;
            case ">" -> compare(a, b) > 0;
            case "<=" -> compare(a, b) <= 0;
            case ">=" -> compare(a, b) >= 0;
            case "like" -> like(string(a), string(b));
            case "+" -> decimal(a).add(decimal(b));
            case "-" -> decimal(a).subtract(decimal(b));
            case "*" -> decimal(a).multiply(decimal(b));
            case "/" -> decimal(a).divide(decimal(b), MathContext.DECIMAL128);
            case "%" -> decimal(a).remainder(decimal(b));
            case "negate" -> decimal(a).negate();
            case "abs" -> decimal(a).abs();
            case "sqrt" -> decimal(a).sqrt(MathContext.DECIMAL128);
            case "ceil" -> decimal(a).setScale(0, RoundingMode.CEILING);
            case "floor" -> decimal(a).setScale(0, RoundingMode.FLOOR);
            case "round" -> {
                int scale = b == null ? 0 : decimal(b).intValueExact();
                if (Math.abs((long) scale) > 65535) throw new IllegalArgumentException("Invalid precision");
                yield decimal(a).setScale(scale, RoundingMode.HALF_UP);
            }
            case "upper" -> string(a).toUpperCase(Locale.ROOT);
            case "lower" -> string(a).toLowerCase(Locale.ROOT);
            case "trim" -> string(a).strip();
            case "length" -> string(a).codePointCount(0, string(a).length());
            case "concat" -> String.join("", args.stream().map(Object::toString).toList());
            case "substr", "substring" -> {
                int[] points = string(a).codePoints().toArray();
                int start = decimal(b).intValueExact();
                int length = args.size() == 3 ? decimal(args.get(2)).intValueExact() : points.length;
                if (start < 1 || length < 0) throw new IllegalArgumentException("Invalid substring range");
                int offset = Math.min(start - 1, points.length);
                yield new String(points, offset, Math.min(length, points.length - offset));
            }
            case "now", "current_timestamp" -> now;
            case "current_date" -> now.toLocalDate();
            case "date" -> date(a);
            case "year" -> date(a).getYear();
            case "month" -> date(a).getMonthValue();
            case "day" -> date(a).getDayOfMonth();
            case "date_add" -> date(a).plusDays(decimal(b).longValueExact());
            default -> throw new IllegalArgumentException("Unknown function " + name);
        };
    }

    private static String string(Object value) {
        if (value instanceof String text) return text;
        throw new IllegalArgumentException("Expected text");
    }

    private static LocalDate date(Object value) {
        if (value instanceof LocalDateTime dt) return dt.toLocalDate();
        return LocalDate.parse(value.toString());
    }

    // Remember only the most recent % and retry it one code point further.
    private static boolean like(String text, String pattern) {
        int[] input = text.codePoints().toArray(), mask = pattern.codePoints().toArray();
        int i = 0, j = 0, retry = -1, start = 0;
        while (i < input.length) {
            if (j < mask.length && mask[j] == '%') {
                retry = ++j;
                start = i;
            } else if (j < mask.length && (mask[j] == '_' || mask[j] == input[i])) {
                i++;
                j++;
            } else if (retry >= 0) {
                j = retry;
                i = ++start;
            } else return false;
        }
        while (j < mask.length && mask[j] == '%') j++;
        return j == mask.length;
    }
}
