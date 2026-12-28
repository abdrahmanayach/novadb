package dev.novadb.studio;

import javafx.animation.*;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Arc;
import javafx.scene.shape.ArcType;
import javafx.util.Duration;

/** A fast query gets a brief completion cue. Longer queries also show an indeterminate spinner. */
final class RunIndicator {
    private final Button run;
    private final Region line = new Region();
    private final Arc spinner = new Arc(0, 0, 7, 7, 25, 270);
    private final RotateTransition rotate = new RotateTransition(Duration.millis(850), spinner);
    private final FadeTransition fade = new FadeTransition(Duration.millis(300), line);
    private final PauseTransition delay = new PauseTransition(Duration.millis(150));
    private final javafx.scene.Node play;
    private boolean running;

    RunIndicator(Button run) {
        this.run = run;
        play = run.getGraphic();
        line.setMouseTransparent(true);
        line.setMaxHeight(2);
        line.setOpacity(0);
        line.getStyleClass().add("execution-line");
        StackPane.setAlignment(line, Pos.BOTTOM_CENTER);
        spinner.setType(ArcType.OPEN);
        spinner.getStyleClass().add("spinner");
        rotate.setByAngle(360);
        rotate.setCycleCount(Animation.INDEFINITE);
        rotate.setInterpolator(Interpolator.LINEAR);
        fade.setToValue(0);
        delay.setOnFinished(event -> {
            run.setGraphic(spinner);
            run.setText("Running");
            rotate.playFromStart();
        });
    }

    Region line() { return line; }

    void start() {
        running = true;
        fade.stop();
        line.setOpacity(1);
        delay.playFromStart();
    }

    void finish() {
        if (!running) return;
        running = false;
        delay.stop();
        rotate.stop();
        run.setText("Run");
        run.setGraphic(play);
        fade.playFromStart();
    }
}
