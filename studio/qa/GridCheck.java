import dev.novadb.studio.Studio;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.*;
import javafx.util.Duration;
import java.util.*;
import java.io.File;
import java.nio.file.*;

public class GridCheck {
    static Studio app;
    static Stage stage;
    static Stage top() {
        return (Stage)Window.getWindows().stream().filter(w -> w instanceof Stage && w.isShowing()).toList().getLast();
    }
    static <T extends Node> List<T> nodes(Class<T> type, String selector) {
        return top().getScene().getRoot().lookupAll(selector).stream().filter(type::isInstance).map(type::cast).toList();
    }
    static void click(String text) {
        Button b = nodes(Button.class,".button").stream().filter(n -> text.equals(n.getText())).findFirst().orElseThrow();
        if(b.isDisabled()) throw new AssertionError(text + " disabled");
        b.fire();
    }
    static void switchTheme(String mode) {
        var theme = (Button)stage.getScene().lookup("#theme");
        check(theme.getAccessibleText().equals("Switch to " + mode + " mode"));
        theme.fire();
    }
    static void rows(String action) {
        var menu = nodes(MenuButton.class,".menu-button").stream().filter(m -> "Rows".equals(m.getText())).findFirst().orElseThrow();
        menu.show();
        var item = menu.getItems().stream().filter(n -> action.equals(n.getText())).findFirst().orElseThrow();
        if(item.isDisable()) throw new AssertionError(action + " disabled");
        menu.hide();
        item.fire();
    }
    static void storage(String title) {
        var menu = (MenuButton)stage.getScene().lookup("#storage");
        menu.show();
        var item = menu.getItems().stream().filter(i -> title.equals(i.getText())).findFirst().orElseThrow();
        menu.hide();
        item.fire();
    }

    static TableView<?> grid() {
        return (TableView<?>)stage.getScene().lookup(".table-view");
    }
    static void check(boolean pass) {
        if (!pass) throw new AssertionError("Unexpected grid: " + grid().getItems());
    }
    static void snap(String name) throws Exception {
        var image = top().getScene().snapshot(null);
        int w=(int)image.getWidth(),h=(int)image.getHeight();
        var out=new java.awt.image.BufferedImage(w,h,java.awt.image.BufferedImage.TYPE_INT_RGB);
        int[] data=new int[w*h];
        image.getPixelReader().getPixels(0,0,w,h,javafx.scene.image.PixelFormat.getIntArgbInstance(),data,0,w);
        out.setRGB(0,0,w,h,data,0,w);
        javax.imageio.ImageIO.write(out,"png",new File(name+".png"));
    }
    static void feedback(String expected) {
        var notice = (Label)stage.getScene().lookup(".toast");
        if (notice == null || !notice.isVisible() || !notice.getText().contains(expected))
            throw new AssertionError("Expected notice " + expected);
    }
    static void verifyThumb() {
        var thumb = (javafx.scene.layout.Region) grid().lookup(".scroll-bar:vertical .thumb");
        var paint = thumb.getBackground().getFills().getFirst().getFill();
        for (String state : List.of("hover", "pressed")) {
            var pseudo = javafx.css.PseudoClass.getPseudoClass(state);
            thumb.pseudoClassStateChanged(pseudo, true);
            thumb.applyCss();
            check(paint.equals(thumb.getBackground().getFills().getFirst().getFill()));
            thumb.pseudoClassStateChanged(pseudo, false);
        }
    }
    static void step(int i) {
        var timer = new PauseTransition(Duration.millis(i==0 ? 2700 : i==36 ? 1250 : 620));
        timer.setOnFinished(e -> Platform.runLater(() -> {
            try {
                System.out.println("Step " + i);
                if(i < 56) step(i+1);
                var editor = (org.fxmisc.richtext.CodeArea) stage.getScene().lookup(".code-area");
                switch(i) {
                    case 0 -> {
                        check(grid().getItems().size()==18);
                        var tabPane = (TabPane) stage.getScene().lookup(".tab-pane");
                        check(tabPane.getTabs().size()==1);
                        var copy = nodes(Button.class, ".button").stream().filter(b -> "Copy".equals(b.getText())).findFirst().orElseThrow();
                        copy.requestFocus();
                        copy.applyCss();
                        check(!copy.isFocusVisible());
                        check(copy.isFocusTraversable());
                        click("offices");
                    }
                    case 1 -> {check(grid().getItems().size()==4);grid().getSelectionModel().select(0);rows("Edit selected row");}
                    case 2 -> {nodes(TextArea.class,".text-area").get(1).setText("Vienna");snap("edit");click("Apply edit");}
                    case 3 -> {feedback("Edit pending");snap("pending");click("Revert");}
                    case 4 -> {check(grid().getItems().getFirst().toString().contains("Amman"));switchTheme("dark");click("New table");}
                    case 5 -> {
                        var fields = nodes(TextField.class,".text-field");
                        fields.get(0).setText("locations");
                        fields.get(2).setText("city");
                        snap("designer");
                        click("Review SQL");
                    }
                    case 6 -> {check(top()==stage);click("Run");}
                    case 7 -> click("locations");
                    case 8 -> rows("Add row");
                    case 9 -> {
                        nodes(ComboBox.class,".combo-box").get(1).getSelectionModel().select(0);
                        nodes(TextArea.class,".text-area").get(1).setText("Oslo");
                        click("Add row");
                    }
                    case 10 -> click("Save changes");
                    case 11 -> {feedback("1 row added");check(grid().getItems().toString().equals("[[1, Oslo]]"));grid().getSelectionModel().select(0);rows("Delete selected rows");}
                    case 12 -> {snap("delete-confirmation");click("Mark for deletion");}
                    case 13 -> {feedback("Save to confirm");check(grid().getItems().isEmpty());click("Revert");}
                    case 14 -> {check(grid().getItems().size()==1);rows("Table structure");}
                    case 15 -> {snap("structure");click("Done");}
                    case 16 -> {click("employees");}
                    case 17 -> {snap("final-dark");switchTheme("light");}
                    case 18 -> snap("final-light");
                    case 19 -> click("locations");
                    case 20 -> { grid().getSelectionModel().select(0); rows("Edit selected row"); }
                    case 21 -> {nodes(TextArea.class,".text-area").get(1).setText("Rome");click("Apply edit");}
                    case 22 -> click("Save changes");
                    case 23 -> {
                        feedback("1 row updated");
                        check(grid().getItems().toString().equals("[[1, Rome]]"));
                        snap("saved");
                        grid().getSelectionModel().select(0);
                        rows("Delete selected rows");
                    }
                    case 24 -> click("Mark for deletion");
                    case 25 -> click("Save changes");
                    case 26 -> {
                        feedback("1 row deleted");
                        check(grid().getItems().isEmpty());
                        editor.replaceText("CREATE TABLE required_fields (id INT NOT NULL, name TEXT NOT NULL);");
                        click("Run");
                    }
                    case 27 -> click("required_fields");
                    case 28 -> rows("Add row");
                    case 29 -> {
                        check(nodes(ComboBox.class,".combo-box").stream().noneMatch(Node::isVisible));
                        snap("required-fields");
                        click("Add row");
                    }
                    case 30 -> {
                        check(top()!=stage);
                        snap("validation");
                        click("Cancel");
                    }
                    case 31 -> {
                        System.out.println("PASS: edits, messages, deletion, required fields, cancel");
                        click("Query history");
                    }
                    case 32 -> {
                        snap("history");
                        nodes(TextField.class, ".text-field").getFirst().setText("nothing_will_match_this");
                        check(nodes(ListView.class, ".list-view").getFirst().getItems().isEmpty());
                        check(nodes(Button.class, ".primary").getFirst().isDisabled());
                        nodes(TextField.class, ".text-field").getFirst().setText("FROM employees");
                    }
                    case 33 -> {
                        check(nodes(TextArea.class, ".preview").getFirst().getText().contains("FROM employees"));
                        click("Open in new tab");
                    }
                    case 34 -> {
                        check(!grid().isVisible());
                        check(nodes(TabPane.class, ".tab-pane").getFirst().getTabs().size()==3);
                        // Hold only the QA worker to exercise the progress branch on fast hardware.
                        var worker=Studio.class.getDeclaredField("worker");
                        worker.setAccessible(true);
                        ((java.util.concurrent.ExecutorService)worker.get(app)).submit(() -> {
                            try { Thread.sleep(1150); }
                            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                        });
                        click("Run");
                    }
                    case 35 -> {
                        check(nodes(Button.class, ".primary").stream().anyMatch(b -> "Running".equals(b.getText())));
                        snap("running");
                    }
                    case 36 -> {
                        check(grid().isVisible() && grid().getItems().size()==18);
                        check(nodes(Button.class, ".primary").stream().anyMatch(b -> "Run".equals(b.getText())));
                        verifyThumb();
                        switchTheme("dark");
                    }
                    case 37 -> {verifyThumb();snap("workspace");click("Query history");}
                    case 38 -> {snap("history-dark");click("Cancel");}
                    case 39 -> {
                        System.out.println("PASS: history search, new tab, progress, scrollbar states");
                        editor.replaceText("select 'x;y'; select a.name, b.id as colleague from employees a cross join employees b order by a.name, b.id");
                        editor.getContextMenu().getItems().stream().filter(item -> item.getText().startsWith("Format SQL"))
                                .findFirst().orElseThrow().fire();
                        check(editor.getText().contains("\nFROM employees"));
                        click("Run");
                    }
                    case 40 -> {
                        check(grid().getItems().size() == 100);
                        snap("pages-dark");
                        click("›");
                    }
                    case 41 -> {click("›"); click("›"); check(grid().getItems().size() == 24); switchTheme("light");}
                    case 42 -> {
                        snap("pages-light");
                        click("‹");
                        check(grid().getItems().size() == 100);
                        editor.replaceText("select name from employees where id = @");
                        click("Run");
                    }
                    case 43 -> {
                        check(!grid().isVisible() && editor.getStyleOfChar(editor.getLength()-1).contains("syntax-error"));
                        snap("sql-error");
                        editor.replaceText("select e.na from employees e");
                        editor.moveTo(11);
                        editor.requestFocus();
                    }
                    case 44 -> editor.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                            "", "", javafx.scene.input.KeyCode.SPACE, false, true, false, false));
                    case 45 -> {
                        var menu = Window.getWindows().stream().filter(w -> w instanceof ContextMenu)
                                .map(w -> (ContextMenu)w).filter(ContextMenu::isShowing).findFirst().orElseThrow();
                        menu.getItems().stream().filter(item -> item.getText().equals("name")).findFirst().orElseThrow().fire();
                        menu.hide();
                        check(editor.getText().equals("select e.name from employees e"));
                        editor.replaceText("select department, count(*) as staff, avg(salary) as mean_salary\n"
                                + "from employees group by department order by staff desc");
                        click("Run");
                    }
                    case 46 -> {check(grid().getItems().size()==5);snap("groups");}
                    case 47 -> storage("New index…");
                    case 48 -> {
                        nodes(TextField.class,".text-field").getFirst().setText("employee_lookup");
                        var checks = nodes(CheckBox.class, ".check-box");
                        for (String name : List.of("department", "salary"))
                            checks.stream().filter(c -> name.equals(c.getText())).findFirst().orElseThrow().fire();
                        snap("index-create");
                        click("Review SQL");
                    }
                    case 49 -> {
                        check(editor.getText().equals("CREATE INDEX employee_lookup ON employees (department, salary);"));
                        click("Run");
                    }
                    case 50 -> storage("Show indexes");
                    case 51 -> {
                        check(grid().getItems().toString().contains("employee_lookup"));
                        snap("indexes");
                        switchTheme("dark");
                        storage("Storage statistics");
                    }
                    case 52 -> {
                        check(grid().getItems().toString().contains("Free pages"));
                        snap("storage");
                        storage("Check database");
                    }
                    case 53 -> {
                        feedback("Database integrity check passed");
                        storage("Compact database…");
                    }
                    case 54 -> click("Apply changes");
                    case 55 -> feedback("Database compacted");
                    case 56 -> {
                        System.out.println("PASS: index creation, storage, check and compaction");
                        app.stop();
                        stage.close();
                        Platform.exit();
                        System.out.println("PASS: scripts, formatter, pages, syntax marker, completion, aggregates");
                    }
                }
            }catch(Throwable failure){failure.printStackTrace();System.exit(1);}
        }));
        timer.play();
    }
    public static void main(String[] args) throws Exception {
        Path test=Files.createTempDirectory(Path.of("."),"qa-");
        System.setProperty("novadb.home", test.toAbsolutePath().toString());
        System.out.println(test);
        Thread.setDefaultUncaughtExceptionHandler((t,f)->{f.printStackTrace();System.exit(2);});
        Platform.startup(()->{app=new Studio();stage=new Stage();app.start(stage);step(0);});
    }
}
