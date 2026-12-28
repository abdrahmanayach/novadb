package dev.novadb.studio;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

final class Ui {
    enum Icon {
        CHECK("M2 8L6 12L14 4"),
        CLOSE("M3 3L13 13M13 3L3 13"),
        EDIT("M2 14L3 10L11 2L14 5L6 13ZM9 4L12 7"),
        ALERT("M8 1L15 14H1ZM8 6V9M8 11V11.2"),
        ADD("M8 2V14M2 8H14"),
        OPEN("M1 13V3H6L8 5H14V7M1 13L3 7H15L13 13Z"),
        TABLE("M1 2H15V14H1ZM1 6H15M1 10H15M6 6V14"),
        DB("M2 4a6 2.5 0 1 0 12 0a6 2.5 0 1 0 -12 0M2 4V12a6 2.5 0 0 0 12 0V4M2 8a6 2.5 0 0 0 12 0"),
        SEARCH("M11 6.5a4.5 4.5 0 1 0 -9 0a4.5 4.5 0 1 0 9 0M10 10L14 14"),
        RUN("M3 2L14 8L3 14Z"),
        CODE("M4 4L1 8L4 12M12 4L15 8L12 12M10 2L6 14"),
        EXPORT("M8 1V10M4 6L8 10L12 6M2 10V14H14V10"),
        HISTORY("M15 8a7 7 0 1 1 -14 0a7 7 0 1 1 14 0ZM8 4V8L11 10"),
        COPY("M6 6H14V15H6ZM3 11H2V1H10V3"),
        RIGHT("M6 4L10 8L6 12"),
        DOWN("M4 6L8 10L12 6"),
        MOON("M14.7 9.25A6.9 6.9 0 1 1 6.75 1.3A5.65 5.65 0 0 0 14.7 9.25Z"),
        SUN("M11 8a3 3 0 1 0 -6 0a3 3 0 1 0 6 0M8 1V2M8 14V15M1 8H2M14 8H15M3 3L4 4M12 12L13 13M3 13L4 12M12 4L13 3");

        final String path;
        Icon(String path) { this.path = path; }
    }

    static Node icon(Icon icon) {
        var path = new SVGPath();
        path.setContent(icon.path);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        path.getStyleClass().add(switch (icon) {
            case RUN -> "triangle";
            case MOON -> "moon";
            default -> "glyph";
        });
        var box = new StackPane(path);
        box.setMinSize(16, 16);
        box.setMaxSize(16, 16);
        return box;
    }

    static Button button(String text, Icon icon, Runnable action) {
        var button = new Button(text, icon(icon));
        button.setOnAction(e -> action.run());
        return button;
    }

    static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    static Region space() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    static HBox bar(String style, Node... controls) {
        var box = new HBox(8, controls);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add(style);
        return box;
    }
}

