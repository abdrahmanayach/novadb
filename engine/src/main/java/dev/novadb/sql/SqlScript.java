package dev.novadb.sql;

import java.util.*;

/** Split on lexer tokens so semicolons in strings or comments remain data. */
public final class SqlScript {
    private SqlScript() {}

    public record Part(String sql, int start, String warning) {}

    public static List<Part> parse(String sql) {
        var parts = new ArrayList<Part>();
        var lexer = new Lexer(sql);
        int start = -1;
        while (true) {
            var token = lexer.next();
            boolean end = token.kind() == Lexer.Kind.END;
            if (end || token.kind() == Lexer.Kind.SYMBOL && token.text().equals(";")) {
                if (start >= 0) {
                    String statement = sql.substring(start, token.offset());
                    try {
                        parts.add(new Part(statement, start, SqlEngine.confirmation(statement)));
                    } catch (IllegalArgumentException error) {
                        throw new Syntax(start, error);
                    }
                    start = -1;
                }
                if (end) break;
            } else if (start < 0) start = token.offset();
        }
        if (parts.isEmpty()) throw lexer.error(0, "Expected SQL");
        return List.copyOf(parts);
    }

    public static final class Syntax extends IllegalArgumentException {
        public final int start;

        Syntax(int start, IllegalArgumentException cause) {
            super(cause.getMessage(), cause);
            this.start = start;
        }
    }
}
