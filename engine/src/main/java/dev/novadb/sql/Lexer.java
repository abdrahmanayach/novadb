package dev.novadb.sql;

import java.util.Locale;

final class Lexer {
    enum Kind { WORD, NUMBER, STRING, SYMBOL, END }
    record Token(Kind kind, String text, int offset) {}

    private final String sql;
    private int cursor;

    Lexer(String sql) {
        this.sql = sql;
    }

    Token next() {
        skipTrivia();
        int start = cursor;
        if (cursor == sql.length()) return new Token(Kind.END, "", start);
        char c = sql.charAt(cursor++);
        if (c == '\'') return string(start);
        if (letter(c)) {
            while (cursor < sql.length()) {
                char next = sql.charAt(cursor);
                if (!letter(next) && !digit(next)) break;
                cursor++;
            }
            return new Token(Kind.WORD, sql.substring(start, cursor).toLowerCase(Locale.ROOT), start);
        }
        if (digit(c)) {
            while (cursor < sql.length() && digit(sql.charAt(cursor))) cursor++;
            if (cursor + 1 < sql.length() && sql.charAt(cursor) == '.' && digit(sql.charAt(cursor + 1))) {
                cursor++;
                while (cursor < sql.length() && digit(sql.charAt(cursor))) cursor++;
            }
            return new Token(Kind.NUMBER, sql.substring(start, cursor), start);
        }
        if ("(),;*-=<>!.+/%".indexOf(c) < 0) throw error(start, "Unexpected character " + c);
        if (cursor < sql.length() && "<>!".indexOf(c) >= 0) {
            char next = sql.charAt(cursor);
            if (next == '=' || (c == '<' && next == '>')) cursor++;
        }
        return new Token(Kind.SYMBOL, sql.substring(start, cursor), start);
    }

    private void skipTrivia() {
        while (cursor < sql.length()) {
            if (Character.isWhitespace(sql.charAt(cursor))) {
                cursor++;
            } else if (sql.startsWith("/*", cursor)) {
                int end = sql.indexOf("*/", cursor + 2);
                if (end < 0) throw error(cursor, "Unterminated comment");
                cursor = end + 2;
            } else if (sql.startsWith("--", cursor)) {
                while (cursor < sql.length() && "\r\n".indexOf(sql.charAt(cursor)) < 0) cursor++;
            } else {
                return;
            }
        }
    }

    private Token string(int start) {
        var value = new StringBuilder();
        while (cursor < sql.length()) {
            char c = sql.charAt(cursor++);
            if (c == '\'') {
                if (cursor == sql.length() || sql.charAt(cursor) != '\'') {
                    return new Token(Kind.STRING, value.toString(), start);
                }
                cursor++;
            }
            value.append(c);
        }
        throw error(start, "Unterminated string");
    }

    IllegalArgumentException error(int offset, String message) {
        String prefix = sql.substring(0, offset);
        long line = 1 + prefix.chars().filter(c -> c == '\n').count();
        int column = offset - prefix.lastIndexOf('\n');
        return new IllegalArgumentException(message + " at line " + line + ", column " + column);
    }

    private static boolean letter(char c) {
        return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }
}
