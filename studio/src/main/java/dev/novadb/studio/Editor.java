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
            "(?<comment>--[^\\n]*|/\\*[\\s\\S]*?\\*/)|(?<string>'(?:''|[^'])*+')|(?<number>\\b\\d+(?:\\.\\d+)?\\b)|"
            + "(?<keyword>\\b(?:"+ SqlTools.WORDS.replace(" ", "|") +")\\b)",
            Pattern.CASE_INSENSITIVE);
    final CodeArea area = new CodeArea();
    final VirtualizedScrollPane<CodeArea> pane = new VirtualizedScrollPane<>(area);

    private final ContextMenu suggestions = new ContextMenu();
    private final java.util.function.Supplier<List<Workspace.Table>> catalog;

    Editor(java.util.function.Supplier<List<Workspace.Table>> catalog) {
        this.catalog = catalog;
        area.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (!event.isShortcutDown() || !area.isEditable()) return;
            if (event.getCode() == javafx.scene.input.KeyCode.SPACE) complete();
            else if (event.isShiftDown() && event.getCode() == javafx.scene.input.KeyCode.F) format();
            else return;
            event.consume();
        });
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
        item(menu, "Complete SQL    Ctrl+Space", this::complete);
        item(menu, "Format SQL    Ctrl+Shift+F", this::format);
        area.setContextMenu(menu);
    }

    private void format() {
        if (!area.isEditable()) return;
        if (area.getSelectedText().isEmpty()) area.replaceText(SqlTools.format(area.getText()));
        else area.replaceSelection(SqlTools.format(area.getSelectedText()));
    }

    private void complete() {
        if (!area.isEditable()) return;
        int caret = area.getCaretPosition();
        var result = SqlTools.complete(area.getText(), caret, catalog.get());
        suggestions.getItems().clear();
        for (String option : result.options()) {
            item(suggestions, option, () -> {
                area.replaceText(result.start(), caret, option);
                area.requestFocus();
            });
        }
        if (!result.options().isEmpty()) area.getCaretBounds().ifPresent(bounds ->
                suggestions.show(area, bounds.getMinX(), bounds.getMaxY() + 3));
    }

    void mark(int start, String message) {
        var position = Pattern.compile("line (\\d+), column (\\d+)").matcher(message);
        if (!position.find() || area.getLength() == 0) return;
        String text = area.getText();
        int offset = start;
        for (int line = 1; line < Integer.parseInt(position.group(1)); line++) {
            int next = text.indexOf('\n', offset);
            if (next < 0) return;
            offset = next + 1;
        }
        offset = Math.min(text.length() - 1, offset + Integer.parseInt(position.group(2)) - 1);
        int end = offset + 1;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) end++;
        area.setStyle(offset, end, List.of("syntax-error"));
        area.moveTo(offset);
        area.requestFollowCaret();
    }

    private void item(ContextMenu menu, String text, Runnable action) {
        var item = new MenuItem(text);
        item.setMnemonicParsing(false);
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
