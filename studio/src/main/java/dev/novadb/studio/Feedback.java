package dev.novadb.studio;

import dev.novadb.Database;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;
import java.util.ArrayList;
import java.util.List;

import static dev.novadb.studio.Ui.*;

/** A single non-blocking notice. Showing the latest result restarts the timeout. */
final class Feedback extends Label {
    private final PauseTransition timeout = new PauseTransition(Duration.seconds(3));

    Feedback() {
        setMouseTransparent(true);
        setVisible(false);
        setWrapText(true);
        setMaxWidth(USE_PREF_SIZE);
        setPrefWidth(USE_COMPUTED_SIZE);
        StackPane.setAlignment(this, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(this, new Insets(0, 24, 94, 0));
        timeout.setOnFinished(event -> setVisible(false));
    }

    void success(String text) { show(text, true); }
    void info(String text) { show(text, false); }

    private void show(String text, boolean saved) {
        setText(text);
        setGraphic(icon(saved ? Icon.CHECK : Icon.EDIT));
        getStyleClass().setAll("label", "toast", saved ? "success" : "info");
        setVisible(true);
        timeout.playFromStart();
    }

    static String summary(List<Database.Change> changes) {
        int added = 0, updated = 0, deleted = 0;
        for (var change : changes) {
            if (change.before() == null) added++;
            else if (change.after() == null) deleted++;
            else updated++;
        }
        var parts = new ArrayList<String>();
        if (added > 0) parts.add(count(added) + " added");
        if (updated > 0) parts.add(count(updated) + " updated");
        if (deleted > 0) parts.add(count(deleted) + " deleted");
        return String.join(", ", parts);
    }

    private static String count(int n) { return n + (n == 1 ? " row" : " rows"); }
}
