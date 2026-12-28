package dev.novadb.studio;

import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static dev.novadb.studio.Ui.*;

/** Successful statements for the current connection only. Never writes SQL to disk. */
final class QueryHistory {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private record Entry(String sql, String time, String detail) {}
    private final List<Entry> entries = new ArrayList<>();

    void clear() { entries.clear(); }

    boolean isEmpty() { return entries.isEmpty(); }

    void remember(String sql, Workspace.Execution execution) {
        var result = execution.result();
        int count = result.rows().size();
        String outcome = result.columns().isEmpty() ? result.message()
                : count + (count == 1 ? " row" : " rows");
        String detail = outcome + String.format("    ·    %.2f ms", execution.nanos() / 1e6);
        entries.removeIf(entry -> entry.sql().equals(sql));
        entries.addFirst(new Entry(sql, LocalTime.now().format(TIME), detail));
        if (entries.size() > 20) entries.removeLast();
    }

    Optional<String> choose(Window owner) {
        var search = new TextField();
        search.setPromptText("Search SQL in this connection");
        search.setAccessibleText("Search query history");
        var list = new ListView<Entry>();
        list.setAccessibleText("Recent queries");
        list.setPlaceholder(label("No matching queries", "muted"));
        list.setFixedCellSize(54);
        list.setPrefHeight(owner.getHeight() < 660 ? 110 : 218);
        list.setCellFactory(view -> new ListCell<>() {
            private final Label query = label("", "query-line");
            private final Label time = label("", "muted");
            private final Label details = label("", "muted");
            private final VBox card = new VBox(3, query, bar("metadata", time, space(), details));
            {
                card.prefWidthProperty().bind(view.widthProperty().subtract(54));
                card.setMaxWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            }
            @Override protected void updateItem(Entry item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(empty ? null : card);
                if (!empty) {
                    String single = item.sql().strip().replaceAll("\\s+", " ");
                    query.setText(single.length() > 80 ? single.substring(0, 79) + "…" : single);
                    time.setText(item.time());
                    details.setText(item.detail());
                }
            }
        });
        var preview = new TextArea();
        preview.getStyleClass().add("preview");
        preview.setAccessibleText("SQL preview");
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(owner.getHeight() < 660 ? 2 : 4);
        preview.setPrefColumnCount(36);
        list.getSelectionModel().selectedItemProperty().addListener((o, old, entry) ->
                preview.setText(entry == null ? "" : entry.sql()));
        Runnable filter = () -> {
            String term = search.getText().strip().toLowerCase(Locale.ROOT);
            list.getItems().setAll(entries.stream()
                    .filter(entry -> entry.sql().toLowerCase(Locale.ROOT).contains(term)).toList());
            list.getSelectionModel().selectFirst();
            list.scrollTo(0);
        };
        search.textProperty().addListener((o, old, text) -> filter.run());
        filter.run();
        var content = new VBox(10, search, list, label("SQL preview", "strong"), preview);
        content.setPrefWidth(540);
        search.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.DOWN) {
                list.requestFocus();
                event.consume();
            }
        });
        return Forms.show(owner, "Query history", content, "Open in new tab",
                () -> list.getSelectionModel().getSelectedItem().sql(), accept -> {
            accept.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
            search.setOnAction(event -> accept.fire());
            list.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.ENTER) accept.fire();
            });
            list.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) accept.fire();
            });
        });
    }
}
