package dev.novadb.cli;

import dev.novadb.Column;
import dev.novadb.Database;
import dev.novadb.sql.SqlEngine;
import dev.novadb.sql.SqlResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.stream.Collectors;

public final class Shell {
    private Shell() {}

    public static void main(String[] args) {
        if (args.length != 1) {
            System.err.println("Usage: novadb filename.nova");
            System.exit(2);
        }
        boolean successful;
        try (var db = Database.open(Path.of(args[0]))) {
            successful = run(db);
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Database error: " + error.getMessage());
            successful = false;
        }
        if (!successful) System.exit(1);
    }

    private static boolean run(Database db) throws IOException {
        var engine = new SqlEngine(db);
        var console = System.console();
        var input = new BufferedReader(new InputStreamReader(System.in));
        if (console != null) {
            console.printf("NovaDB | One SQL statement per line | .tables | .exit%n");
        }
        while (true) {
            String line = console == null ? input.readLine() : console.readLine("nova> ");
            if (line == null || line.strip().equals(".exit")) return true;
            String sql = line.strip();
            if (sql.isEmpty() || sql.startsWith("--")) continue;
            if (sql.equals(".tables")) {
                db.tableNames().forEach(System.out::println);
                continue;
            }
            try {
                print(engine.execute(sql));
            } catch (IllegalArgumentException error) {
                System.err.println("SQL error: " + error.getMessage());
                if (console == null) return false;
            }
        }
    }

    private static void print(SqlResult result) {
        if (result.columns().isEmpty()) {
            System.out.println(result.message());
            return;
        }
        System.out.println(result.columns().stream().map(Column::name).collect(Collectors.joining(" | ")));
        for (var row : result.rows()) {
            System.out.println(row.stream().map(String::valueOf).collect(Collectors.joining(" | ")));
        }
        System.out.println(result.rows().size() + " row(s)");
    }
}
