package dev.novadb.studio;

import dev.novadb.Column;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Quoted CSV supports doubled quotes, embedded newlines and unquoted NULL. */
final class Csv {
    static List<List<Object>> read(Path file, List<Column> columns) throws IOException {
        if (Files.size(file) > 8 * 1024 * 1024) throw new IOException("Import limit is 8 MiB");
        String text = Files.readString(file);
        int pos = text.startsWith("\uFEFF") ? 1 : 0;
        var result = new ArrayList<List<Object>>();
        boolean header = true;
        while (pos < text.length()) {
            var fields = new ArrayList<String>();
            boolean more;
            do {
                if (fields.size() >= columns.size()) throw new IOException("Too many fields in CSV record " + (result.size()+2));
                boolean quoted = pos < text.length() && text.charAt(pos) == '"';
                var field = new StringBuilder();
                if (quoted) {
                    pos++;
                    while (true) {
                        if (pos == text.length()) throw new IOException("Unclosed CSV quote");
                        char c = text.charAt(pos++);
                        if (c == '"') {
                            if (pos == text.length() || text.charAt(pos) != '"') break;
                            pos++;
                        }
                        field.append(c);
                    }
                } else {
                    while (pos < text.length() && ",\r\n".indexOf(text.charAt(pos)) < 0) {
                        if (text.charAt(pos) == '"') throw new IOException("Unexpected CSV quote");
                        field.append(text.charAt(pos++));
                    }
                }
                fields.add(!quoted && field.toString().equals("NULL") ? null : field.toString());
                more = pos < text.length() && text.charAt(pos) == ',';
                if (more) pos++;
            } while (more);
            if (pos < text.length()) {
                char end = text.charAt(pos++);
                if (end != '\r' && end != '\n') throw new IOException("Expected end of CSV record");
                if (end == '\r' && pos < text.length() && text.charAt(pos) == '\n') pos++;
            }
            if (header) {
                if (!fields.equals(columns.stream().map(Column::name).toList()))
                    throw new IOException("CSV headers must match all table columns in order.");
                header = false;
                continue;
            }
            if (fields.size() != columns.size()) throw new IOException("Missing CSV fields at record " + (result.size()+2));
            var row = new ArrayList<Object>();
            for (int i = 0; i < fields.size(); i++) {
                String value = fields.get(i);
                row.add(value == null ? null : columns.get(i).parse(value));
            }
            result.add(row);
            if (result.size() > 10000) throw new IOException("Import limit is 10,000 rows");
        }
        if (result.isEmpty()) throw new IOException("No data rows in CSV");
        return result;
    }
}
