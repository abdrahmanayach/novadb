package dev.novadb.studio;

import dev.novadb.sql.SqlResult;
import dev.novadb.Column;
import dev.novadb.Database;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.input.MouseButton;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import static dev.novadb.studio.Ui.*;

final class Results extends VBox {
    private static final int PAGE_SIZE = 100;
    private final java.util.ArrayList<List<Object>> all = new java.util.ArrayList<>();
    private final Button previous = new Button("‹");
    private final Button next = new Button("›");
    private final Label pageNumber = label("", "muted");
    private final HBox pages = new HBox(4, previous, pageNumber, next);
    private int page;
    private final Label count = label("", "muted");
    private final TableView<List<Object>> grid = new TableView<>();
    private final Label message = label("", "message");
    private final Button copy = button("Copy", Icon.COPY, this::copy);
    private final Button export;
    private final StackPane content = new StackPane(grid, message);

    private final MenuButton rows = new MenuButton("Rows", icon(Icon.TABLE));
    private final Button commit = new Button("Save changes");
    private final Button revert = new Button("Revert");
    private final Label changes = label("", "strong");
    private final HBox pendingBar = bar("pending", changes, space(), revert, commit);
    final SimpleBooleanProperty dirty = new SimpleBooleanProperty();
    private SqlResult source;
    private dev.novadb.Keys keys = dev.novadb.Keys.EMPTY;
    private Edits edits;
    private long elapsed;

    private final Feedback feedback;

    Results(Runnable save, Runnable persist, Runnable load, Feedback feedback) {
        this.feedback = feedback;
        getStyleClass().add("results");
        export = button("Export CSV", Icon.EXPORT, save);
        pendingBar.visibleProperty().bind(dirty);
        pendingBar.managedProperty().bind(dirty);
        commit.getStyleClass().add("primary");
        commit.setOnAction(e -> persist.run());
        revert.setOnAction(e -> {
            display(source, elapsed, keys);
            feedback.info("Pending changes reverted");
        });
        rows.getItems().addAll(action("Add row", () -> edit(-1, 0)),
                action("Edit selected row", this::editSelected), action("Delete selected rows", this::remove),
                new SeparatorMenuItem(), action("Import CSV…", load), action("Table structure", this::structure));
        rows.setOnShowing(event -> {
            int selected = grid.getSelectionModel().getSelectedIndices().size();
            rows.getItems().get(1).setDisable(selected != 1);
            rows.getItems().get(2).setDisable(selected == 0);
        });
        grid.setRowFactory(view -> {
            var row = new TableRow<List<Object>>() {
                @Override protected void updateItem(List<Object> item, boolean empty) {
                    super.updateItem(item, empty);
                    pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("modified"),
                            !empty && edits != null && edits.changed(item));
                }
            };
            var menu = new ContextMenu(action("Edit row", () -> edit(row.getIndex(), 0)),
                    action("Delete selected rows", this::remove));
            row.setOnContextMenuRequested(e -> {
                if (row.isEmpty() || rows.isDisabled()) return;
                if (!row.isSelected()) grid.getSelectionModel().clearAndSelect(row.getIndex());
                menu.show(row, e.getScreenX(), e.getScreenY());
                e.consume();
            });
            return row;
        });
        grid.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        grid.setPlaceholder(label("No matching rows", "muted"));
        grid.setFixedCellSize(34);
        grid.setOnKeyPressed(e -> {
            if (e.isShortcutDown() && e.getCode() == KeyCode.C) copy();
        });
        copy.setTooltip(new Tooltip("Copy selected rows or all rows with headings"));
        message.setWrapText(true);
        VBox.setVgrow(content, Priority.ALWAYS);
        count.visibleProperty().bind(widthProperty().greaterThan(javafx.beans.binding.Bindings.when(pages.visibleProperty()).then(805).otherwise(615)));
        count.managedProperty().bind(count.visibleProperty());
        pages.setAlignment(javafx.geometry.Pos.CENTER);
        pages.managedProperty().bind(pages.visibleProperty());
        previous.setGraphic(icon(Icon.RIGHT));
        previous.getGraphic().setRotate(180);
        next.setGraphic(icon(Icon.RIGHT));
        for (Button button : List.of(previous, next)) {
            button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            button.setMinWidth(28);
        }
        previous.setAccessibleText("Previous results page");
        next.setAccessibleText("Next results page");
        previous.setOnAction(e -> showPage(page - 1));
        next.setOnAction(e -> showPage(page + 1));
        grid.setSortPolicy(view -> {
            if (view.getComparator() != null) {
                all.sort(view.getComparator());
                showPage(0);
            }
            return true;
        });
        getChildren().addAll(bar("tools", icon(Icon.TABLE), label("Results", "heading"),
                count, space(), pages, rows, copy, export), content, pendingBar);
        notice("Run a query to see results.", false);
    }

    private void showPage(int requested) {
        int last = Math.max(0, (all.size() - 1) / PAGE_SIZE);
        page = Math.clamp(requested, 0, last);
        int start = page * PAGE_SIZE;
        grid.getSelectionModel().clearSelection();
        grid.getItems().setAll(all.subList(start, Math.min(start + PAGE_SIZE, all.size())));
        grid.scrollTo(0);
        pages.setVisible(last > 0);
        previous.setDisable(page == 0);
        next.setDisable(page == last);
        pageNumber.setText((page + 1) + " / " + (last + 1));
    }

    void notice(String text, boolean error) {
        all.clear();
        pages.setVisible(false);
        source = null;
        edits = null;
        dirty.set(false);
        rows.setText("Rows");
        rows.setDisable(true);
        count.setText("");
        message.setText(text);
        message.getStyleClass().setAll(error ? "error" : "message");
        message.setVisible(true);
        grid.setVisible(false);
        grid.setItems(FXCollections.observableArrayList());
        grid.getColumns().clear();
        copy.setDisable(true);
        export.setDisable(true);
    }

    void display(SqlResult result, long nanos, dev.novadb.Keys keys) {
        this.keys = keys;
        if (result.columns().isEmpty()) {
            notice(result.message(), false);
            return;
        }
        boolean reuse = source != null && source.columns().equals(result.columns());
        dirty.set(false);
        grid.getSelectionModel().clearSelection();
        grid.getSortOrder().clear();
        if (!reuse) grid.getColumns().clear();
        source = result;
        elapsed = nanos;
        edits = new Edits(result);
        rows.setDisable(result.table() == null);
        rows.setTooltip(new Tooltip(result.table() == null ? "Select all columns in table order to edit" :
                "Manage rows in " + result.table()));
        message.setVisible(false);
        grid.setVisible(true);
        copy.setDisable(false);
        export.setDisable(false);
        int size = result.rows().size();
        count.setText(String.format("  %d %s   ·   %.2f ms", size, size == 1 ? "row" : "rows", nanos / 1e6));
        grid.setColumnResizePolicy(result.columns().size() > 5
                ? TableView.UNCONSTRAINED_RESIZE_POLICY : TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
        if (!reuse) configureColumns(result);
        all.clear();
        all.addAll(result.rows());
        showPage(0);
        rows.setText(result.table() == null ? "Read only" : "Rows");
    }

    private void configureColumns(SqlResult result) {
        for (int i = 0; i < result.columns().size(); i++) {
            int index = i;
            var field = result.columns().get(i);
            var column = new TableColumn<List<Object>, Object>(field.name());
            column.setReorderable(false);
            column.setComparator((a, b) -> {
                if (a instanceof Number && b instanceof Number)
                    return new java.math.BigDecimal(a.toString()).compareTo(new java.math.BigDecimal(b.toString()));
                if (a == null || b == null || a.getClass() == b.getClass()) return dev.novadb.Values.compare(a, b);
                return a.toString().compareTo(b.toString());
            });
            if (result.columns().size() > 1 && (field.name().equals("id") || field.primary())) column.setMaxWidth(130);
            column.setMinWidth(field.type() == dev.novadb.Column.Type.INTEGER ? 73 : 117);
            column.setPrefWidth(field.type() == dev.novadb.Column.Type.INTEGER ? 112 : 210);
            column.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(data.getValue().get(index)));
            column.setCellFactory(c -> new TableCell<>() {
                {
                    setOnMouseClicked(event -> {
                        if (!isEmpty() && !rows.isDisabled() && event.getButton() == MouseButton.PRIMARY
                                && event.getClickCount() == 2) edit(getIndex(), index);
                    });
                }
                @Override protected void updateItem(Object value, boolean empty) {
                    super.updateItem(value, empty);
                    setText(empty ? null : value == null ? "NULL" : value == Column.Default.VALUE ? "DEFAULT" : value.toString());
                    setStyle(!empty && (value == null || value == Column.Default.VALUE)
                            ? "-fx-text-fill: -nv-muted; -fx-font-style: italic;" : "");
                    setTooltip(empty || getText().length() < 8 ? null : new Tooltip(getText()));
                }
            });
            grid.getColumns().add(column);
        }
    }

    void showRunning() {
        if (!grid.isVisible()) {
            message.getStyleClass().setAll("message");
            message.setText("Running query…");
        }
    }

    void committed() {
        dirty.set(false);
        edits = new Edits(source);
    }

    private MenuItem action(String title, Runnable task) {
        var item = new MenuItem(title);
        item.setOnAction(e -> task.run());
        return item;
    }

    private void structure() {
        Forms.structure(getScene().getWindow(), source.table(), source.columns(), keys);
    }

    private void editSelected() {
        int index = grid.getSelectionModel().getSelectedIndex();
        if (index >= 0) edit(index, 0);
    }

    private void edit(int index, int field) {
        var before = index < 0 ? null : grid.getItems().get(index);
        Forms.row(getScene().getWindow(), source.table(), source.columns(), before, field).ifPresent(after -> {
            if (after.equals(before)) {
                feedback.info("No changes to apply");
                return;
            }
            edits.replace(before, after);
            if (index < 0) {
                all.add(after);
                showPage(Integer.MAX_VALUE);
                grid.scrollTo(grid.getItems().size()-1);
            } else {
                all.set(page * PAGE_SIZE + index, after);
                grid.getItems().set(index, after);
            }
            changed();
            feedback.info(!dirty.get() ? "Original values restored" :
                    index < 0 ? "New row pending · Save to add it" : "Edit pending · Save to update the row");
        });
    }

    private void remove() {
        var indexes = List.copyOf(grid.getSelectionModel().getSelectedIndices());
        if (indexes.isEmpty() || !Forms.confirm(getScene().getWindow(),
                "Mark " + indexes.size() + (indexes.size() == 1 ? " row" : " rows")
                        + " in " + source.table() + " for deletion?\n\n"
                        + "You can revert this change until you save.", "Mark for deletion")) return;
        for (int index : indexes.reversed()) edits.replace(all.remove(page * PAGE_SIZE + index), null);
        showPage(page);
        feedback.info(edits.count() == 0 ? "Unsaved rows removed" :
                indexes.size() + (indexes.size() == 1 ? " row removed" : " rows removed") + " · Save to confirm");
        changed();
    }

    void append(List<List<Object>> imported) {
        for (var row : imported) edits.replace(null, row);
        all.addAll(imported);
        showPage(Integer.MAX_VALUE);
        grid.scrollTo(grid.getItems().size() - 1);
        changed();
    }

    private void changed() {
        changes.setText(edits.count() + " pending  ·  " + source.table());
        changes.setMinWidth(0);
        commit.setMinWidth(Region.USE_PREF_SIZE);
        revert.setMinWidth(Region.USE_PREF_SIZE);
        dirty.set(edits.count() != 0);
        int total = all.size();
        count.setText(total + (total == 1 ? " row" : " rows"));
        copy.setDisable(dirty.get());
        export.setDisable(dirty.get());
        grid.refresh();
    }

    String table() { return source.table(); }
    List<Column> columns() { return source.columns(); }
    List<Database.Change> changes() { return edits.changes(all); }

    private List<String> headers() {
        return grid.getColumns().stream().map(TableColumn::getText).toList();
    }

    private void copy() {
        if (!grid.isVisible() || dirty.get()) return;
        var selected = grid.getSelectionModel().getSelectedItems();
        var rows = selected.isEmpty() ? all : selected;
        var text = new StringBuilder(String.join("\t", headers()));
        for (var row : rows) {
            text.append('\n').append(row.stream().map(v -> v == null ? "NULL" : v.toString()).collect(Collectors.joining("\t")));
        }
        var clipboard = new ClipboardContent();
        clipboard.putString(text.toString());
        if (Clipboard.getSystemClipboard().setContent(clipboard))
            feedback.success(rows.size() + (rows.size() == 1 ? " row copied" : " rows copied"));
        else feedback.info("Clipboard unavailable");
    }

    record Export(List<String> headers, List<List<Object>> rows) {
        void write(Path file) throws IOException {
            try (var writer = Files.newBufferedWriter(file)) {
                writer.write(csv(headers));
                for (var row : rows) writer.write(csv(row));
            }
        }

        private static String csv(List<?> row) {
            return row.stream().map(v -> v == null ? "NULL" : "\"" + v.toString().replace("\"", "\"\"") + "\"")
                    .collect(Collectors.joining(",", "", "\r\n"));
        }
    }

    Export snapshot() {
        return new Export(headers(), List.copyOf(all));
    }
}
