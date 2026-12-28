package dev.novadb.studio;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import static dev.novadb.studio.Ui.*;

final class Explorer extends VBox {
    private final Label file = label("No database", "strong");
    private final TextField search = new TextField();
    private final VBox items = new VBox(2);
    private final Set<String> expanded = new HashSet<>();
    private final Consumer<String> browse;
    private final Consumer<String> review;
    private final MenuButton storage = new MenuButton("", icon(Icon.DB));
    private List<Workspace.Table> tables = List.of();
    private String selected = "";
    private HBox activeEntry;
    private final javafx.beans.property.BooleanProperty locked =
            new javafx.beans.property.SimpleBooleanProperty();

    void setBrowsingLocked(boolean value) {
        locked.set(value);
    }

    Explorer(Consumer<String> browse, Consumer<String> review, Consumer<String> execute) {
        this.review = review;
        storage.setId("storage");
        storage.setAccessibleText("Storage and indexes");
        storage.setTooltip(new Tooltip("Storage and indexes"));
        storage.disableProperty().bind(locked);
        var create = new MenuItem("New index…");
        create.setOnAction(e -> Forms.index(getScene().getWindow(), tables).ifPresent(review));
        storage.setOnShowing(e -> create.setDisable(tables.stream().allMatch(t -> t.columns().isEmpty())));
        storage.getItems().addAll(create, action("Show indexes", () -> execute.accept("SHOW INDEXES;")),
                action("Storage statistics", () -> execute.accept("SHOW STORAGE;")), new SeparatorMenuItem(),
                action("Check database", () -> execute.accept("CHECK DATABASE;")),
                action("Compact database…", () -> execute.accept("VACUUM;")));
        this.browse = browse;
        getStyleClass().add("sidebar");
        search.setPromptText("Filter tables");
        search.textProperty().addListener((o, old, value) -> refresh());
        HBox.setHgrow(search, Priority.ALWAYS);
        var scroll = new ScrollPane(items);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        file.setGraphic(icon(Icon.DB));
        var filter = bar("search", icon(Icon.SEARCH), search);
        VBox.setMargin(filter, new javafx.geometry.Insets(0, 13, 0, 13));
        search.focusedProperty().addListener((o, old, focused) ->
                filter.setStyle(focused ? "-fx-border-color: -nv-accent;" : ""));
        getChildren().addAll(bar("tools", label("Database explorer", "heading"), space(), storage),
                bar("file", file), filter, scroll);
    }

    private static MenuItem action(String text, Runnable task) {
        var item = new MenuItem(text);
        item.setMnemonicParsing(false);
        item.setOnAction(e -> task.run());
        return item;
    }

    void reset(Workspace.Connection connection) {
        file.setText(connection.file().getFileName().toString());
        file.setTooltip(new Tooltip(connection.file().toString()));
        expanded.clear();
        selected = connection.tables().isEmpty() ? "" : connection.tables().getFirst().name();
        expanded.add(selected);
        search.clear();
        tables = connection.tables();
        refresh();
    }

    List<Workspace.Table> catalog() { return tables; }

    void update(List<Workspace.Table> tables) {
        if (this.tables.equals(tables)) return;
        this.tables = tables;
        refresh();
    }

    private void refresh() {
        activeEntry = null;
        items.getChildren().setAll(bar("caption", label((tables.stream().anyMatch(t -> t.columns().isEmpty())
                ? "TABLES & VIEWS   " : "TABLES   ") + tables.size(), "small")));
        for (var table : tables) {
            String name = table.name();
            if (!name.contains(search.getText().strip().toLowerCase(java.util.Locale.ROOT))) continue;
            boolean open = expanded.contains(name);
            var fields = new VBox(2);
            fields.setVisible(open);
            fields.managedProperty().bind(fields.visibleProperty());
            var arrow = new Button("", icon(open ? Icon.DOWN : Icon.RIGHT));
            arrow.setOnAction(event -> {
                boolean show = !fields.isVisible();
                if (show) expanded.add(name);
                else expanded.remove(name);
                fields.setVisible(show);
                arrow.setGraphic(icon(show ? Icon.DOWN : Icon.RIGHT));
                arrow.requestFocus();
            });
            if (table.columns().isEmpty()) {
                arrow.setVisible(false);
                arrow.setManaged(false);
            }
            arrow.setAccessibleText("Toggle columns for " + name);
            var title = new Button(name, icon(Icon.TABLE));
            title.setMnemonicParsing(false);
            title.disableProperty().bind(locked);
            title.setTooltip(new Tooltip((table.columns().isEmpty() ? "Preview view " : "Preview ") + name + " · up to 100 rows"));
            title.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(title, Priority.ALWAYS);
            var entry = bar("entry", arrow, title);
            if (name.equals(selected)) {
                entry.getStyleClass().add("active");
                activeEntry = entry;
            }
            title.setOnAction(event -> {
                if (activeEntry != entry) {
                    if (activeEntry != null) activeEntry.getStyleClass().remove("active");
                    activeEntry = entry;
                    entry.getStyleClass().add("active");
                }
                selected = name;
                if (!fields.isVisible()) {
                    expanded.add(name);
                    fields.setVisible(true);
                    arrow.setGraphic(icon(Icon.DOWN));
                }
                browse.accept(name);
            });
            items.getChildren().addAll(entry, fields);
            for (var field : table.columns()) {
                var type = label(field.displayType(), "type");
                type.setMinWidth(Region.USE_PREF_SIZE);
                fields.getChildren().add(bar("field", new Label(field.name()), space(), type));
            }
            for (var index : table.indexes()) {
                String type = index.automatic() ? "KEY" : index.unique() ? "UNIQUE" : "INDEX";
                var text = new Label(index.automatic() ? String.join(", ", index.columns()) : index.name());
                text.setMnemonicParsing(false);
                text.setTooltip(new Tooltip(index.name() + " (" + String.join(", ", index.columns()) + ")"));
                var line = bar("field", text, space(), label(type, "type"));
                if (!index.automatic()) {
                    var menu = new ContextMenu(action("Drop index…", () -> review.accept("DROP INDEX " + index.name() + ";")));
                    line.setOnContextMenuRequested(e -> {
                        if (!locked.get()) menu.show(line, e.getScreenX(), e.getScreenY());
                    });
                }
                fields.getChildren().add(line);
            }
        }
        if (items.getChildren().size() == 1) {
            items.getChildren().add(bar("caption", label(tables.isEmpty() ?
                    "No tables yet" : "No matching tables", "muted")));
        }
    }
}
