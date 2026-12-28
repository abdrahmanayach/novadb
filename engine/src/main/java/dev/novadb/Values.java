package dev.novadb;

/** Inputs have already been converted to their column type. */
public final class Values {
    private Values() {}

    @SuppressWarnings("unchecked")
    public static int compare(Object a, Object b) {
        if (a == b) return 0;
        if (a == null) return -1;
        if (b == null) return 1;
        return ((Comparable<Object>) a).compareTo(b);
    }

    public static boolean test(Object a, String operator, Object b) {
        if (operator.equals("is null")) return a == null;
        if (operator.equals("is not null")) return a != null;
        if (a == null || b == null) return false;
        int order = compare(a, b);
        return switch (operator) {
            case "=" -> order == 0;
            case "!=", "<>" -> order != 0;
            case "<" -> order < 0;
            case "<=" -> order <= 0;
            case ">" -> order > 0;
            case ">=" -> order >= 0;
            default -> throw new IllegalArgumentException("Invalid comparison: " + operator);
        };
    }
}
