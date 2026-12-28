package dev.novadb.studio;

import dev.novadb.sql.SqlScript;
import java.util.List;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.Scene;
import javafx.scene.control.*;
import java.util.HashMap;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static dev.novadb.studio.Ui.*;

public final class Studio extends Application {
    private final Workspace workspace = new Workspace();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Path home = Path.of(System.getProperty("novadb.home", ".")).toAbsolutePath().normalize();
    private final Path preference = home.resolve(".studio-theme");
    private final HashMap<Path, java.util.List<Tab>> drafts = new HashMap<>();
    private final TabPane tabs = new TabPane();
    private final Button newQuery = button("", Icon.ADD, () -> addQuery(""));
    private int queryNumber;
    private Path activeFile;
    private final Explorer explorer = new Explorer(this::browse, this::addQuery, this::maintenance);
    private Editor editor = new Editor(explorer::catalog);
    private final Feedback feedback = new Feedback();
    private final Results results = new Results(this::export, this::saveChanges, this::importCsv, feedback);
    private final Button designer = button("New table", Icon.TABLE, this::design);
    private String displayedQuery;
    private final Label status = label("Starting…", "muted");
    private final Label position = label("", "muted");
    private final Label database = label("Disconnected", "status-name");
    private final Button theme = button("", Icon.MOON, this::toggleTheme);
    private final Button run = button("Run", Icon.RUN, this::execute);
    private final Button open = button("Open database", Icon.OPEN, () -> choose(false));
    private final Button create = button("New database", Icon.ADD, () -> choose(true));
    private final QueryHistory recent = new QueryHistory();
    private final Button history = button("Query history", Icon.HISTORY,
            this::showHistory);
    private final RunIndicator activity = new RunIndicator(run);
    private final Circle indicator = new Circle(4);
    private Stage window;
    private boolean dark;
    private boolean connected;
    private boolean busy;
    private final javafx.animation.PauseTransition progress =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(200));

    @Override public void start(Stage stage) {
        window = stage;
        var mark = new javafx.scene.image.Image(Studio.class.getResourceAsStream("/icon.png"));
        stage.getIcons().add(mark);
        create.setTooltip(new Tooltip("Create an empty .nova database (Ctrl+N)"));
        open.setTooltip(new Tooltip("Open an existing .nova file (Ctrl+O)"));
        history.setTooltip(new Tooltip("Search recent queries (Ctrl+H)"));
        history.setMinWidth(Region.USE_PREF_SIZE);
        theme.setId("theme");
        theme.getStyleClass().add("theme-button");
        var header = bar("header", create, open, new Separator(Orientation.VERTICAL), designer,
                space(), history, new Separator(Orientation.VERTICAL), theme);
        run.getStyleClass().add("primary");
        history.setDisable(true);
        newQuery.setTooltip(new Tooltip("New SQL query (Ctrl+T)"));
        newQuery.setAccessibleText("New SQL query");
        var host = new StackPane(editor.pane);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.SELECTED_TAB);
        tabs.setMinWidth(110);
        tabs.setMaxHeight(40);
        tabs.setMaxWidth(Region.USE_PREF_SIZE);
        tabs.prefWidthProperty().bind(javafx.beans.binding.Bindings.size(tabs.getTabs()).multiply(103).add(8));
        HBox.setHgrow(tabs, Priority.ALWAYS);
        tabs.getSelectionModel().selectedItemProperty().addListener((o, old, chosen) -> {
            if (chosen == null) return;
            editor = (Editor) chosen.getUserData();
            host.getChildren().setAll(editor.pane);
            editor.area.requestFocus();
            updatePosition();
            results.notice("Run a query to see results.", false);
        });
        var shortcut = label("Ctrl + Enter", "muted");
        shortcut.visibleProperty().bind(window.widthProperty().greaterThan(900));
        shortcut.managedProperty().bind(shortcut.visibleProperty());
        var toolbar = bar("tools", tabs, newQuery, space(), shortcut, run);
        run.setPrefWidth(110);
        run.setMinWidth(110);
        var query = new VBox(new StackPane(toolbar, activity.line()), host);
        VBox.setVgrow(host, Priority.ALWAYS);
        query.setMinHeight(142);
        results.setMinHeight(148);
        var vertical = new SplitPane(query, results);
        vertical.setOrientation(Orientation.VERTICAL);
        vertical.setDividerPositions(.40);
        explorer.setMinWidth(195);
        explorer.setMaxWidth(460);
        vertical.setMinWidth(555);
        SplitPane.setResizableWithParent(explorer, false);
        var panes = new SplitPane(explorer, vertical);
        panes.setDividerPositions(.216);
        var footer = bar("footer", indicator, database, new Separator(Orientation.VERTICAL),
                status, space(), position, new Separator(Orientation.VERTICAL), label("UTF-8", "muted"));
        var workspaceView = new BorderPane(panes, header, null, footer, null);
        var scene = new Scene(new StackPane(workspaceView, feedback), 1210, 795);
        // Keep controls visually stable during short jobs. Only lock input until the worker returns.
        scene.addEventFilter(javafx.scene.input.InputEvent.ANY, event -> {
            if (busy && (event instanceof KeyEvent || event.getEventType() == javafx.scene.input.MouseEvent.MOUSE_PRESSED
                    || event.getEventType() == javafx.scene.input.MouseEvent.MOUSE_CLICKED)) event.consume();
        });
        stage.setScene(scene);
        stage.setTitle("NovaDB Studio");
        stage.setMinWidth(810);
        stage.setMinHeight(510);
        try {
            String saved = Files.exists(preference) ? Files.readString(preference).strip() : "";
            dark = saved.equals("Dark") || saved.equals("Graphite");
        } catch (IOException ignored) {
            dark = false;
        }
        applyTheme();
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::shortcut);

        results.dirty.addListener((o, old, pending) -> {
            updateActions();
            status.setText(pending ? "Save or revert before switching" : "Ready");
        });
        stage.setOnCloseRequest(event -> {
            if (busy) {
                status.setText("Wait for the operation to finish before closing.");
                event.consume();
            } else if (results.dirty.get() && !Forms.confirm(window, "Discard pending row changes?", "Discard")) {
                event.consume();
            }
        });
        updateActions();
        stage.show();
        connect(home.resolve("studio-sample.nova"), false, true);
    }

    private void addQuery(String text) {
        var page = new Editor(explorer::catalog);
        var tab = new Tab("Query " + ++queryNumber);
        tab.setGraphic(icon(Icon.CODE));
        tab.setUserData(page);
        tab.setOnCloseRequest(event -> {
            if (tabs.getTabs().size() == 1 || (!page.area.getText().isBlank()
                    && !Forms.confirm(window, "Close " + tab.getText() + " and discard its SQL?", "Close tab")))
                event.consume();
        });
        tab.closableProperty().bind(javafx.beans.binding.Bindings.size(tabs.getTabs()).greaterThan(1));
        page.area.caretPositionProperty().addListener((o, old, value) -> {
            if (page == editor) updatePosition();
        });
        page.area.plainTextChanges().subscribe(change -> {
            if (page == editor) Platform.runLater(this::updatePosition);
        });
        tabs.getTabs().add(tab);
        tabs.getSelectionModel().select(tab);
        page.area.replaceText(text);
        page.area.requestFocus();
    }

    private void updatePosition() {
        position.setText("Ln " + (editor.area.getCurrentParagraph() + 1)
                + ", Col " + (editor.area.getCaretColumn() + 1));
    }

    private void shortcut(KeyEvent key) {
        if (!key.isShortcutDown()) return;
        switch (key.getCode()) {
            case H -> { history.fire(); }
            case ENTER -> run.fire();
            case T -> newQuery.fire();
            case O -> open.fire();
            case N -> create.fire();
            default -> { return; }
        }
        key.consume();
    }

    private void showHistory() {
        recent.choose(window).ifPresent(this::addQuery);
    }

    private void toggleTheme() {
        dark = !dark;
        applyTheme();
        try {
            Files.writeString(preference, dark ? "Dark" : "Blue");
        } catch (IOException e) {
            status.setText("Could not save theme preference");
        }
    }

    private void applyTheme() {
        String action = dark ? "Switch to light mode" : "Switch to dark mode";
        theme.setGraphic(icon(dark ? Icon.SUN : Icon.MOON));
        theme.setTooltip(new Tooltip(action));
        theme.setAccessibleText(action);
        window.getScene().getStylesheets().setAll(
                Studio.class.getResource(dark ? "/dark.css" : "/blue.css").toExternalForm(),
                Studio.class.getResource("/studio.css").toExternalForm());
    }

    private void choose(boolean fresh) {
        var chooser = new FileChooser();
        chooser.setTitle(fresh ? "Create a database" : "Open a database");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("NovaDB database", "*.nova"));
        var file = fresh ? chooser.showSaveDialog(window) : chooser.showOpenDialog(window);
        if (file == null) return;
        Path path = file.toPath();
        if (fresh && !file.getName().endsWith(".nova")) path = Path.of(path + ".nova");
        if (fresh && java.nio.file.Files.exists(path)) {
            Forms.failure(window, "This database already exists. Use Open database or choose another name.");
            return;
        }
        connect(path, fresh, false);
    }

    private void connect(Path path, boolean fresh, boolean demo) {
        submit("Opening database…", () -> workspace.connect(path, fresh, demo), connection -> {
            if (activeFile != null) drafts.put(activeFile, java.util.List.copyOf(tabs.getTabs()));
            tabs.getTabs().clear();
            activeFile = connection.file();
            connected = true;
            updateActions();
            indicator.getStyleClass().setAll("online");
            database.setText(connection.file().getFileName().toString());
            window.setTitle(database.getText() + " — NovaDB Studio");
            explorer.reset(connection);
            recent.clear();
            history.setDisable(true);
            status.setText("Connected");
            if (!demo) feedback.success((fresh ? "Created " : "Opened ") + database.getText());
            if (!drafts.containsKey(activeFile)) addQuery("");
            else {
                tabs.getTabs().addAll(drafts.get(activeFile));
                tabs.getSelectionModel().selectFirst();
                results.notice("Drafts restored. Run the query to refresh results.", false);
                return;
            }
            if (connection.tables().isEmpty()) {
                editor.area.replaceText("CREATE TABLE users (id INTEGER, name TEXT);");
                results.notice("Empty database. Edit the example or run it to create your first table.", false);
            } else if (demo && connection.tables().getFirst().name().equals("employees")) {
                editor.area.replaceText(Sample.QUERY);
                execute(false);
            } else {
                browse(connection.tables().getFirst().name());
            }
            editor.area.getUndoManager().forgetHistory();
            editor.area.requestFocus();
            updatePosition();
        });
    }

    private void browse(String table) {
        editor.area.requestFocus();
        editor.area.replaceText("SELECT * FROM " + table + " LIMIT 100;");
        execute(false);
    }

    private void maintenance(String sql) {
        if (!connected || busy || results.dirty.get()) return;
        addQuery(sql);
        execute(true);
    }

    private void design() {
        Forms.design(window).ifPresent(sql -> {
            addQuery(sql);
            status.setText("Review SQL, then run to create the table");
        });
    }

    private void saveChanges() {
        String table = results.table();
        var changes = results.changes();
        String query = displayedQuery;
        submit("Saving…", () -> {
            workspace.save(table, changes);
            return Feedback.summary(changes);
        }, summary -> {
            results.committed();
            feedback.success(summary + " · " + table);
            refresh(query, summary, false);
        });
    }

    private void importCsv() {
        var picker = new FileChooser();
        picker.setTitle("Import into " + results.table());
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        var file = picker.showOpenDialog(window);
        if (file == null) return;
        var schema = results.columns();
        submit("Reading CSV…", () -> Csv.read(file.toPath(), schema), rows -> {
            results.append(rows);
            status.setText("Review imported rows before saving");
        });
    }

    private void execute() { execute(true); }

    private void execute(boolean manual) {
        if (!connected || busy || results.dirty.get()) return;
        String sql = editor.area.getSelectedText();
        int start = sql.isBlank() ? 0 : editor.area.getSelection().getStart();
        if (sql.isBlank()) sql = editor.area.getText();
        List<SqlScript.Part> parts;
        try {
            parts = SqlScript.parse(sql);
        } catch (IllegalArgumentException error) {
            editor.mark(start + (error instanceof SqlScript.Syntax syntax ? syntax.start : 0), error.getMessage());
            results.notice(error.getMessage(), true);
            status.setText("Check the SQL syntax");
            return;
        }
        for (var part : parts) {
            if (part.warning() != null && !Forms.confirm(window, part.warning(), "Apply changes")) return;
        }
        if (manual) activity.start();
        String completion = parts.size() == 1 ? "Query completed" : parts.size() + " statements · last result";
        refresh(sql, parts, completion, !manual);
    }

    private void refresh(String statement, String completion, boolean focusEditor) {
        refresh(statement, SqlScript.parse(statement), completion, focusEditor);
    }

    private void refresh(String statement, List<SqlScript.Part> parts, String completion, boolean focusEditor) {
        submit("Running…", () -> workspace.batch(parts), batch -> {
            var execution = batch.execution();
            explorer.update(execution.tables());
            if (batch.failure() != null) {
                results.notice(batch.failure(), true);
                status.setText("Script stopped");
                return;
            }
            // Saving grid edits must never rerun an earlier mutation from the script.
            displayedQuery = parts.getLast().sql();
            var keys = execution.tables().stream().filter(t -> t.name().equals(execution.result().table()))
                    .map(Workspace.Table::keys).findFirst().orElse(dev.novadb.Keys.EMPTY);
            results.display(execution.result(), execution.nanos(), keys);
            recent.remember(statement, execution);
            history.setDisable(false);
            if (execution.result().columns().isEmpty()) feedback.success(execution.result().message());
            status.setText(completion);
            if (focusEditor) editor.area.requestFocus();
        });
    }

    private void export() {
        var chooser = new FileChooser();
        chooser.setTitle("Export query results");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        chooser.setInitialFileName("results.csv");
        var file = chooser.showSaveDialog(window);
        if (file == null) return;
        if (!file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".csv")) {
            status.setText("Choose a .csv file");
            return;
        }
        var data = results.snapshot();
        submit("Exporting…", () -> {
            data.write(file.toPath());
            return file.getName();
        }, name -> {
            status.setText("Saved " + name);
            feedback.success("Exported " + name);
        });
    }

    private void setBusy(boolean value) {
        busy = value;
        if (!value) {
            progress.stop();
            activity.finish();
        }
    }

    private void updateActions() {
        boolean value = results.dirty.get();
        tabs.setDisable(value);
        newQuery.setDisable(value || !connected);
        designer.setDisable(value || !connected);
        run.setDisable(value || !connected);
        explorer.setBrowsingLocked(value);
        open.setDisable(value);
        create.setDisable(value);
        editor.area.setEditable(!value);
        history.setDisable(value || recent.isEmpty());
    }

    private <T> void submit(String text, Callable<T> job, Consumer<T> success) {
        setBusy(true);
        progress.setOnFinished(e -> {
            status.setText(text);
            if ("Running…".equals(text)) results.showRunning();
        });
        progress.playFromStart();
        worker.execute(() -> {
            try {
                var value = job.call();
                Platform.runLater(() -> {
                    setBusy(false);
                    success.accept(value);
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    setBusy(false);
                    status.setText("Operation failed");
                    if (results.dirty.get() || text.equals("Opening database…") || text.equals("Reading CSV…") || text.equals("Exporting…")) {
                        Forms.failure(window, e.getMessage());
                    } else {
                        results.notice(e.getMessage(), true);
                    }
                });
            }
        });
    }

    @Override public void stop() {
        worker.execute(() -> {
            try {
                workspace.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
        worker.shutdown();
    }
}
