package dev.novadb.studio;

import java.util.List;
import java.util.regex.Pattern;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.StyleSpansBuilder;
import org.fxmisc.flowless.VirtualizedScrollPane;

final class Editor {
    private static final Pattern TOKEN = Pattern.compile(
            "(?<comment>--[^\\n]*)|(?<string>'(?:''|[^'])*+')|(?<number>\\b\\d+(?:\\.\\d+)?\\b)|"
            + "(?<keyword>\\b(?:select|from|where|order|by|asc|desc|limit|insert|into|values|create|table|integer|int|text|bigint|boolean|double|decimal|varchar|date|datetime|blob|update|set|delete|drop|alter|add|column|truncate|primary|key|unique|default|check|references|autoincrement|is|not|null|true|false)\\b)",
            Pattern.CASE_INSENSITIVE);
    final CodeArea area = new CodeArea();
    final VirtualizedScrollPane<CodeArea> pane = new VirtualizedScrollPane<>(area);

    Editor() {
        area.setParagraphGraphicFactory(LineNumberFactory.get(area));
        area.setAccessibleText("SQL editor");
        area.plainTextChanges().subscribe(change -> highlight());
        var menu = new ContextMenu();
        item(menu, "Undo", area::undo);
        item(menu, "Redo", area::redo);
        item(menu, "Cut", area::cut);
        item(menu, "Copy", area::copy);
        item(menu, "Paste", area::paste);
        item(menu, "Select all", area::selectAll);
        area.setContextMenu(menu);
    }

    private void item(ContextMenu menu, String text, Runnable action) {
        var item = new MenuItem(text);
        item.setOnAction(e -> action.run());
        menu.getItems().add(item);
    }

    private void highlight() {
        String sql = area.getText();
        if (sql.isEmpty()) return;
        var spans = new StyleSpansBuilder<java.util.Collection<String>>();
        var matcher = TOKEN.matcher(sql);
        int end = 0;
        while (matcher.find()) {
            spans.add(List.of(), matcher.start() - end);
            String style = matcher.group("comment") != null ? "comment"
                    : matcher.group("string") != null ? "literal"
                    : matcher.group("number") != null ? "number" : "keyword";
            spans.add(List.of(style), matcher.end() - matcher.start());
            end = matcher.end();
        }
        spans.add(List.of(), sql.length() - end);
        area.setStyleSpans(0, spans.create());
    }
}
