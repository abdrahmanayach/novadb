package dev.novadb.studio;

import java.util.*;
import java.util.regex.Pattern;

/** Editor operations must also tolerate incomplete statements. */
final class SqlTools {
    static final String WORDS = "select from where order by asc desc limit insert into values create table "
            + "integer int text bigint boolean double decimal varchar date datetime blob update set delete drop "
            + "alter add column truncate primary key unique default check references autoincrement is not null true false "
            + "and or like in between distinct offset inner left right full outer cross join on as group having "
            + "count sum avg min max case when then else end coalesce cast exists union all intersect except with view "
            + "rename to modify type foreign cascade upper lower concat trim length substring abs round sqrt floor ceil "
            + "year month day date_add current_date current_timestamp now index indexes show storage vacuum database";
    private static final Set<String> KEYWORDS = Set.of(WORDS.split(" "));
    private static final Set<String> BREAK = Set.of("from", "where", "order", "group", "having", "limit",
            "offset", "inner", "left", "right", "cross", "full", "union", "intersect", "except");
    private static final Pattern TOKEN = Pattern.compile(
            "--[^\\r\\n]*|/\\*[\\s\\S]*?(?:\\*/|\\z)|'(?:''|[^'])*+(?:'|\\z)|[a-zA-Z_][a-zA-Z_0-9]*|;|\\s+|.");
    private static final Pattern SOURCE = Pattern.compile(
            "(?i)\\b(?:from|join|update|into)\\s+(\\w+)(?:\\s+(?:as\\s+)?(\\w+))?");

    private SqlTools() {}

    static String format(String sql) {
        var matcher = TOKEN.matcher(sql);
        var text = new StringBuilder();
        boolean space = false;
        while (matcher.find()) {
            String token = matcher.group();
            String word = token.toLowerCase(Locale.ROOT);
            if (token.isBlank()) {
                space = true;
                continue;
            }
            if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
                if (BREAK.contains(word)) text.append('\n');
                else if (space) text.append(' ');
            }
            text.append(KEYWORDS.contains(word) ? word.toUpperCase(Locale.ROOT) : token);
            if (token.startsWith("--") || token.equals(";")) text.append('\n');
            space = false;
        }
        return text.toString().strip();
    }

    record Completion(int start, List<String> options) {}

    static Completion complete(String text, int caret, List<Workspace.Table> tables) {
        int start = caret;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) start--;
        String prefix = text.substring(start, caret).toLowerCase(Locale.ROOT);
        String before = text.substring(0, start).stripTrailing().toLowerCase(Locale.ROOT);
        var aliases = new HashMap<String, String>();
        var matcher = SOURCE.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            aliases.put(matcher.group(1), matcher.group(1));
            if (matcher.group(2) != null && !KEYWORDS.contains(matcher.group(2)))
                aliases.put(matcher.group(2), matcher.group(1));
        }
        var options = new LinkedHashSet<String>();
        var qualifier = Pattern.compile("(\\w+)\\.$").matcher(before);
        if (qualifier.find()) {
            String owner = qualifier.group(1);
            tables.stream().filter(t -> t.name().equals(aliases.getOrDefault(owner, owner)))
                    .forEach(t -> t.columns().forEach(c -> options.add(c.name())));
        } else if (before.matches("(?s).*\\b(from|join|update|into|table)")) {
            tables.forEach(t -> options.add(t.name()));
        } else {
            for (var table : tables)
                if (aliases.containsValue(table.name())) table.columns().forEach(c -> options.add(c.name()));
            for (String word : WORDS.split(" ")) options.add(word.toUpperCase(Locale.ROOT));
            tables.forEach(t -> options.add(t.name()));
        }
        return new Completion(start, options.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                .limit(16).toList());
    }
}
