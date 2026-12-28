package dev.novadb.studio;

import dev.novadb.Column;
import dev.novadb.sql.SqlEngine;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

import static dev.novadb.studio.Ui.*;

final class Forms {
    private Forms() {}

    private static <T> Optional<T> show(Window owner, String title, Node body,
                                        String action, Supplier<T> validate) {
        return show(owner, title, body, action, validate, button -> {});
    }

    static <T> Optional<T> show(Window owner, String title, Node body, String action,
                                Supplier<T> validate, java.util.function.Consumer<Button> setup) {
        var dialog = new Stage(javafx.stage.StageStyle.TRANSPARENT);
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(title);
        if (owner instanceof Stage parent) dialog.getIcons().addAll(parent.getIcons());
        var result = new ArrayList<T>();
        var error = label("", "validation");
        error.setMaxWidth(510);
        error.setWrapText(true);
        error.managedProperty().bind(error.visibleProperty());
        error.setVisible(false);
        var cancel = new Button("Cancel");
        cancel.setCancelButton(true);
        cancel.setOnAction(e -> dialog.close());
        var save = new Button(action);
        save.getStyleClass().add("primary");
        save.setOnAction(e -> {
            try {
                result.add(validate.get());
                dialog.close();
            } catch (IllegalArgumentException failure) {
                error.setText(failure.getMessage());
                error.setVisible(true);
                dialog.sizeToScene();
            }
        });
        setup.accept(save);
        boolean warning = title.equals("Confirm changes") || title.equals("Unable to complete action");
        var dismiss = button("", Icon.CLOSE, dialog::close);
        dismiss.setAccessibleText("Close dialog");
        Icon symbol = warning ? Icon.ALERT : title.equals("Query history") ? Icon.HISTORY :
                title.startsWith("Edit row") ? Icon.EDIT : title.startsWith("Add row") ? Icon.ADD : Icon.TABLE;
        var heading = bar("dialog-title", icon(symbol),
                label(title, "dialog-heading"), space(), dismiss);
        var actions = bar("actions", space(), cancel, save);
        if (action.equals("Done") || action.equals("OK")) {
            actions.getChildren().remove(cancel);
            heading.getChildren().remove(dismiss);
        }
        if (action.equals("Discard") || action.equals("Mark for deletion")
                || (warning && body instanceof Label prompt && prompt.getText().matches("(?i)(delete|drop|remove).*")))
            save.getStyleClass().add("danger");
        var root = new VBox(16, heading, body, error, actions);
        root.setPadding(new Insets(20));
        root.getStyleClass().add("form");
        var outer = new StackPane(root);
        outer.getStyleClass().add("dialog-frame");
        var scene = new Scene(outer, javafx.scene.paint.Color.TRANSPARENT);
        scene.addEventHandler(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ESCAPE) dialog.close();
        });
        double[] offset = new double[2];
        heading.setOnMousePressed(e -> {
            offset[0] = e.getScreenX() - dialog.getX();
            offset[1] = e.getScreenY() - dialog.getY();
        });
        heading.setOnMouseDragged(e -> {
            dialog.setX(e.getScreenX() - offset[0]);
            dialog.setY(e.getScreenY() - offset[1]);
        });
        scene.getStylesheets().setAll(owner.getScene().getStylesheets());
        dialog.setScene(scene);
        dialog.setResizable(false);
        dialog.setOnShown(event -> {
            if (body.lookup(".text-field") instanceof TextField input) input.requestFocus();
            dialog.setX(owner.getX() + (owner.getWidth() - dialog.getWidth()) / 2);
            dialog.setY(owner.getY() + (owner.getHeight() - dialog.getHeight()) / 2);
        });
        dialog.showAndWait();
        return result.stream().findFirst();
    }

    static void failure(Window owner, String message) {
        var text = new Label(message);
        text.setPrefWidth(425);
        text.setWrapText(true);
        show(owner, "Unable to complete action", text, "OK", () -> true);
    }

    static boolean confirm(Window owner, String message, String action) {
        var text = label(message, "prompt");
        text.setWrapText(true);
        text.setPrefWidth(410);
        return show(owner, "Confirm changes", text, action, () -> true).isPresent();
    }

    private static ScrollPane scroll(Node content, int width, int height) {
        var scroll = new ScrollPane(content);
        scroll.getStyleClass().add("fields");
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(width);
        scroll.setPrefViewportHeight(height);
        return scroll;
    }

    static Optional<List<Object>> row(Window owner, String table, List<Column> columns,
                                      List<Object> existing, int focus) {
        var body = new VBox(12);
        body.setPadding(new Insets(6, 12, 8, 2));
        var readers = new ArrayList<Supplier<Object>>();
        for (int i = 0; i < columns.size(); i++) {
            Column field = columns.get(i);
            var name = label(field.name() + (field.required() ? " *" : ""), "strong");
            name.setPrefWidth(150);
            name.setTooltip(new Tooltip(field.name()));
            var type = label(field.displayType(), "type");
            var editor = new TextArea();
            editor.setPrefRowCount(1);
            editor.setPrefColumnCount(18);
            editor.setAccessibleText(field.name());
            editor.setMinHeight(36);
            editor.setPrefHeight(36);
            editor.setMinWidth(0);
            editor.setWrapText(true);
            editor.textProperty().addListener((o, old, text) ->
                    editor.setPrefHeight(text.contains("\n") || text.length() > 45 ? 78 : 36));
            HBox.setHgrow(editor, Priority.ALWAYS);
            var mode = new ComboBox<String>();
            mode.getItems().add("Value");
            if (!field.required()) mode.getItems().add("NULL");
            if (field.auto() || field.defaultValue() != null) mode.getItems().add("Default");
            Object value = existing == null ? Column.Default.VALUE : existing.get(i);
            if (value == null) mode.setValue("NULL");
            else if (value == Column.Default.VALUE) {
                mode.setValue(mode.getItems().contains("Default") ? "Default" :
                        field.required() ? "Value" : "NULL");
            } else {
                mode.setValue("Value");
                editor.setText(value.toString());
            }
            mode.setPrefWidth(108);
            mode.setMinWidth(108);
            mode.setAccessibleText(field.name() + " value mode");
            boolean hasOptions = mode.getItems().size() > 1;
            mode.setManaged(hasOptions);
            mode.setVisible(hasOptions);
            mode.setTooltip(new Tooltip("Enter a value or use a database option"));
            var placeholder = label("", "hint");
            placeholder.setMaxWidth(Double.MAX_VALUE);
            placeholder.setMouseTransparent(true);
            placeholder.visibleProperty().bind(editor.disabledProperty());
            Runnable describe = () -> placeholder.setText("NULL".equals(mode.getValue()) ? "No value" :
                    field.auto() ? "Generated on save" : "Default: " + field.defaultValue());
            describe.run();
            mode.valueProperty().addListener((o, old, choice) -> {
                describe.run();
                if ("Value".equals(choice)) javafx.application.Platform.runLater(editor::requestFocus);
            });
            var box = new StackPane(editor, placeholder);
            box.getStyleClass().add("value-box");
            box.setMinWidth(115);
            HBox.setHgrow(box, Priority.ALWAYS);
            box.focusWithinProperty().addListener((o, old, focused) ->
                    box.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("editing"), focused));
            editor.disableProperty().bind(mode.valueProperty().isNotEqualTo("Value"));
            if (i == focus) javafx.application.Platform.runLater(() -> {
                if (editor.isDisabled()) mode.requestFocus();
                else editor.requestFocus();
            });
            body.getChildren().add(bar("input", new VBox(2, name, type), box, mode));
            readers.add(() -> switch (mode.getValue()) {
                case "NULL" -> null;
                case "Default" -> Column.Default.VALUE;
                default -> {
                    try {
                        yield field.parse(editor.getText());
                    } catch (IllegalArgumentException invalid) {
                        editor.requestFocus();
                        editor.selectAll();
                        throw new IllegalArgumentException("Enter a valid " + field.displayType()
                                + " value for " + field.name() + ".");
                    }
                }
            });
        }
        return show(owner, (existing == null ? "Add row" : "Edit row") + " — " + table,
                scroll(body, 535, Math.min(355, 10 + columns.size() * 52)),
                existing == null ? "Add row" : "Apply edit",
                () -> readers.stream().map(Supplier::get).toList());
    }

    static void structure(Window owner, String table, List<Column> columns, dev.novadb.Keys keys) {
        var fields = new VBox(12);
        fields.setPadding(new Insets(14));
        for (var c : columns) {
            var details = new ArrayList<String>();
            if (c.primary()) details.add("Primary key");
            if (c.auto()) details.add("Auto");
            if (c.unique() && !c.primary()) details.add("Unique");
            if (c.required()) details.add("Required");
            if (c.defaultValue() != null) details.add("Default " + c.defaultValue());
            if (c.check() != null) details.add("Check " + c.check().operator() + " " + c.check().value());
            if (c.reference() != null) details.add("References " + c.reference().table() + "." + c.reference().column());
            var line = label(String.join("  ·  ", details), "muted");
            line.setWrapText(true);
            fields.getChildren().add(new VBox(3, bar("input", label(c.name(), "strong"),
                    space(), label(c.displayType(), "type")), line));
        }
        if (!keys.primary().isEmpty()) {
            var description = label("Primary key (" + String.join(", ", keys.primary()) + ")", "strong");
            description.setWrapText(true);
            fields.getChildren().add(description);
        }
        for (var fk : keys.foreign()) {
            var description = label("Foreign key (" + String.join(", ", fk.local()) + ") references "
                    + fk.parent() + " (" + String.join(", ", fk.remote()) + ")"
                    + (fk.update() ? " · Cascade updates" : "") + (fk.delete() ? " · Cascade deletes" : ""), "muted");
            description.setWrapText(true);
            fields.getChildren().add(description);
        }
        show(owner, "Table structure — " + table, scroll(fields, 450, 310), "Done", () -> true);
    }

    static Optional<String> index(Window owner, List<Workspace.Table> catalog) {
        var table = new ComboBox<String>();
        table.getItems().setAll(catalog.stream().filter(t -> !t.columns().isEmpty()).map(Workspace.Table::name).toList());
        table.setMaxWidth(Double.MAX_VALUE);
        var name = new TextField();
        name.setPromptText("Index name");
        name.setAccessibleText("Index name");
        var unique = new CheckBox("Require unique values");
        var fields = new VBox(8);
        fields.setPadding(new Insets(10));
        var selected = new ArrayList<String>();
        var order = label("Select columns in key order", "muted");
        order.setWrapText(true);
        order.setMaxWidth(370);
        table.valueProperty().addListener((obs, previous, target) -> {
            fields.getChildren().clear();
            selected.clear();
            order.setText("Select columns in key order");
            var schema = catalog.stream().filter(t -> t.name().equals(target)).findFirst().orElseThrow();
            for (var column : schema.columns()) {
                var check = new CheckBox(column.name());
                check.setMnemonicParsing(false);
                check.selectedProperty().addListener((o, old, value) -> {
                    if (value) selected.add(column.name());
                    else selected.remove(column.name());
                    order.setText(selected.isEmpty() ? "Select columns in key order" : String.join(" → ", selected));
                });
                fields.getChildren().add(check);
            }
        });
        table.getSelectionModel().selectFirst();
        var body = new VBox(10, label("Table", "strong"), table, name, unique,
                label("Columns", "strong"), scroll(fields, 370, 155), order);
        return show(owner, "New index", body, "Review SQL", () -> {
            String index = identifier(name.getText());
            if (selected.isEmpty()) throw new IllegalArgumentException("Choose at least one column.");
            return "CREATE " + (unique.isSelected() ? "UNIQUE " : "") + "INDEX " + index
                    + " ON " + table.getValue() + " (" + String.join(", ", selected) + ");";
        });
    }

    private static String identifier(String text) {
        String value = text.strip().toLowerCase(Locale.ROOT);
        if (!value.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalArgumentException("Use letters, digits and underscores. Start with a letter or underscore.");
        return value;
    }

    static Optional<String> design(Window owner) {
        var table = new TextField();
        table.setPromptText("Table name");
        table.setAccessibleText("Table name");
        var fields = new VBox(7);
        fields.setPadding(new Insets(8));
        var columns = new ArrayList<Definition>();
        var add = button("Add column", Icon.ADD, () -> {
            var definition = new Definition(columns.isEmpty());
            columns.add(definition);
            fields.getChildren().add(definition.line);
            if (fields.getScene() != null) {
                javafx.application.Platform.runLater(() -> {
                    definition.name.requestFocus();
                    ((ScrollPane) fields.getScene().lookup(".fields")).setVvalue(1);
                });
            }
            definition.remove.setOnAction(event -> {
                fields.getChildren().remove(definition.line);
                columns.remove(definition);
            });
        });
        add.fire();
        add.fire();
        var layout = new VBox(12, label("Table name", "strong"), table,
                bar("section", label("Columns", "strong"), space(), add), scroll(fields, 650, 126),
                label("Review the generated SQL in the editor before running it.", "muted"));
        return show(owner, "New table", layout, "Review SQL", () -> {
            if (columns.isEmpty()) throw new IllegalArgumentException("Add at least one column.");
            String name = identifier(table.getText());
            var names = new java.util.HashSet<String>();
            for (var c : columns) {
                if (!names.add(identifier(c.name.getText()))) throw new IllegalArgumentException("Duplicate column name.");
            }
            if (columns.stream().filter(c -> c.key.isSelected()).count() > 1)
                throw new IllegalArgumentException("Choose one primary key.");
            String sql = "CREATE TABLE " + name + " (\n    " +
                    String.join(",\n    ", columns.stream().map(Definition::sql).toList()) + "\n);";
            SqlEngine.confirmation(sql);
            return sql;
        });
    }

    private static final class Definition {
        final TextField name = new TextField();
        final ComboBox<String> type = new ComboBox<>();
        final CheckBox key = new CheckBox("Key");
        final CheckBox auto = new CheckBox("Auto");
        final CheckBox required = new CheckBox("Required");
        final CheckBox unique = new CheckBox("Unique");
        final Button remove = new Button("Remove");
        final HBox line = bar("input", name, type, key, auto, required, unique, remove);

        Definition(boolean first) {
            name.setPrefWidth(120);
            name.setPromptText("Column name");
            type.getItems().addAll("INTEGER", "TEXT", "BOOLEAN", "BIGINT", "DECIMAL", "DOUBLE",
                    "VARCHAR(100)", "DATE", "DATETIME", "BLOB");
            type.setValue(first ? "INTEGER" : "TEXT");
            type.setPrefWidth(142);
            if (first) name.setText("id");
            key.setTooltip(new Tooltip("Primary key · required and unique"));
            auto.setTooltip(new Tooltip("Generate an increasing integer ID"));
            key.setSelected(first);
            auto.setSelected(first);
            auto.disabledProperty().addListener((o, old, disabled) -> {
                if (disabled) auto.setSelected(false);
            });
            auto.disableProperty().bind(key.selectedProperty().not().or(type.valueProperty().isNotEqualTo("INTEGER")));
            required.setSelected(first);
            unique.setSelected(first);
            key.selectedProperty().addListener((o, old, primary) -> {
                required.setSelected(primary);
                unique.setSelected(primary);
            });
            required.disableProperty().bind(key.selectedProperty());
            unique.disableProperty().bind(key.selectedProperty());
        }

        String sql() {
            String text = identifier(name.getText()) + " " + type.getValue();
            if (key.isSelected()) return text + " PRIMARY KEY" +
                    (auto.isSelected() && !auto.isDisabled() ? " AUTOINCREMENT" : "");
            return text + (required.isSelected() ? " NOT NULL" : "") + (unique.isSelected() ? " UNIQUE" : "");
        }
    }
}
