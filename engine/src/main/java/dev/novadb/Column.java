package dev.novadb;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.regex.Pattern;

public record Column(String name, Type type, int length, boolean required, boolean unique,
                     boolean primary, boolean auto, Object defaultValue, Reference reference, Check check) {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    public enum Type { INTEGER, TEXT, BOOLEAN, BIGINT, DECIMAL, DOUBLE, VARCHAR, DATE, DATETIME, BLOB }
    public enum Default { VALUE }
    public record Reference(String table, String column) {
        public Reference {
            validateName(table);
            validateName(column);
        }
    }

    public record Check(String operator, Object value) {}

    public record Blob(String hex) implements Comparable<Blob> {
        public Blob {
            hex = HexFormat.of().formatHex(HexFormat.of().parseHex(hex));
        }
        @Override public int compareTo(Blob other) { return hex.compareTo(other.hex); }
        @Override public String toString() { return hex; }
    }

    public Column(String name, Type type) {
        this(name, type, 0, false, false, false, false, null, null, null);
    }

    public Column {
        validateName(name);
        if (type == null) throw new IllegalArgumentException("Missing column type");
        if (type == Type.VARCHAR ? length < 1 || length > 65535 : length != 0)
            throw new IllegalArgumentException("VARCHAR length must be 1–65535");
        if (primary) {
            required = true;
            unique = true;
        }
        if (auto && (!primary || type != Type.INTEGER || defaultValue != null))
            throw new IllegalArgumentException("AUTOINCREMENT needs an INTEGER PRIMARY KEY without a default");
        if (defaultValue != null) defaultValue = convert(name, type, length, defaultValue);
        if (check != null) {
            if (check.value == null) throw new IllegalArgumentException("CHECK requires a literal");
            check = new Check(check.operator, convert(name, type, length, check.value));
            Values.test(check.value, check.operator, check.value);
        }
    }

    public String displayType() {
        return type == Type.VARCHAR ? "VARCHAR(" + length + ")" : type.name();
    }

    public Object convert(Object value) {
        return value == null ? null : convert(name, type, length, value);
    }

    /** Editor, CSV and file decoder input. SQL text literals are handled separately. */
    public Object parse(String text) {
        try {
            return switch (type) {
                case INTEGER -> Integer.valueOf(text);
                case BIGINT -> Long.valueOf(text);
                case DECIMAL -> convert(new BigDecimal(text));
                case DOUBLE -> convert(Double.valueOf(text));
                case BOOLEAN -> {
                    if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false"))
                        throw new IllegalArgumentException();
                    yield Boolean.valueOf(text);
                }
                default -> convert(text);
            };
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(name + " requires " + displayType(), ex);
        }
    }

    private static Object convert(String name, Type type, int length, Object value) {
        try {
            return switch (type) {
                case INTEGER -> new BigDecimal(((Number) value).toString()).intValueExact();
                case BIGINT -> new BigDecimal(((Number) value).toString()).longValueExact();
                case DECIMAL -> {
                    var decimal = new BigDecimal(((Number) value).toString());
                    if (Math.abs((long) decimal.scale()) > 65535) throw new IllegalArgumentException();
                    yield decimal.stripTrailingZeros();
                }
                case DOUBLE -> {
                    double number = ((Number) value).doubleValue();
                    if (!Double.isFinite(number)) throw new IllegalArgumentException();
                    yield number == 0 ? 0.0 : number;
                }
                case BOOLEAN -> (Boolean) value;
                case TEXT, VARCHAR -> {
                    String text = (String) value;
                    if (length > 0 && text.codePointCount(0, text.length()) > length)
                        throw new IllegalArgumentException();
                    yield text;
                }
                case DATE -> value instanceof LocalDate ? value : LocalDate.parse((String) value);
                case DATETIME -> value instanceof LocalDateTime ? value :
                        LocalDateTime.parse(((String) value).replace(' ', 'T'));
                case BLOB -> value instanceof Blob ? value : new Blob((String) value);
            };
        } catch (RuntimeException badValue) {
            throw new IllegalArgumentException(name + " requires " + type +
                    (length > 0 ? "(" + length + ")" : ""), badValue);
        }
    }

    static void validateName(String name) {
        if (name == null || !IDENTIFIER.matcher(name).matches())
            throw new IllegalArgumentException("Invalid identifier: " + name);
    }
}
