import javafx.application.*;
import javafx.stage.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.animation.*;
import javafx.util.*;
import java.io.*;
import dev.novadb.studio.Studio;
import org.fxmisc.richtext.CodeArea;

public class Preview {
    static Studio app;
    static Stage stage;
    static Button button(String title) {
        return (Button)stage.getScene().getRoot().lookupAll(".button").stream()
            .filter(n->n instanceof Button b && title.equals(b.getText())).findFirst().orElseThrow();
    }
    static void snap(String name) throws Exception {
        var image = stage.getScene().snapshot(null);
        int w=(int)image.getWidth(),h=(int)image.getHeight();
        var out=new java.awt.image.BufferedImage(w,h,java.awt.image.BufferedImage.TYPE_INT_RGB);
        int[] data=new int[w*h];
        image.getPixelReader().getPixels(0,0,w,h,PixelFormat.getIntArgbInstance(),data,0,w);
        out.setRGB(0,0,w,h,data,0,w);
        javax.imageio.ImageIO.write(out,"png",new File(name+".png"));
    }
    static void step(int i){
        var delay=new PauseTransition(Duration.millis(i==0?2100:650));
        delay.setOnFinished(e->{
          try {
            var root=stage.getScene().getRoot();
            var editor=(CodeArea)root.lookup(".code-area");
            var filter=(TextField) root.lookup(".text-field");
            var arrow=(Button)root.lookupAll(".button").stream()
                .filter(b->"Toggle columns for offices".equals(b.getAccessibleText())).findFirst().orElseThrow();
            switch(i) {
                case 0 -> {
                    filter.requestFocus();
                    filter.setText("off");
                }
                case 1 -> {arrow.requestFocus();arrow.fire();}
                case 2 -> {
                    if(stage.getScene().getFocusOwner()!=arrow) throw new AssertionError("Arrow focus lost");
                    button("offices").requestFocus();
                    var existing = button("offices");
                    existing.fire();
                    if (button("offices") != existing || root.lookup(".sidebar").isDisabled()
                            || root.lookup(".table-view").isDisabled() || root.lookup(".tab-pane").isDisabled())
                        throw new AssertionError("Preview replaced or dimmed the workspace");
                }
                case 3 -> {
                    if(stage.getScene().getFocusOwner()!=editor || !filter.getText().equals("off"))
                        throw new AssertionError("Unexpected focus "+stage.getScene().getFocusOwner());
                    if(((TableView<?>)root.lookup(".table-view")).getItems().size()!=4)
                        throw new AssertionError("Missing rows");
                    System.out.println("PASS: arrow, editor focus, preserved filter and results");
                    filter.clear();
                }
                case 4 -> {button("employees").fire();}
                case 5 -> {
                    if (stage.getScene().getFocusOwner() != editor) throw new AssertionError("Lost focus on second preview");
                    button("projects").fire();
                }
                case 6 -> {
                    if (stage.getScene().getFocusOwner() != editor) throw new AssertionError("Lost focus on third preview");
                    snap("light-revised");((Button)root.lookup("#theme")).fire();}
                case 7 -> {snap("dark-revised");stage.setWidth(815);stage.setHeight(555);}
                case 8 -> {snap("narrow-revised");((Button)root.lookup("#theme")).fire();app.stop();stage.close();Platform.exit();return;}
            }
            step(i+1);
          }catch(Throwable ex){ex.printStackTrace();System.exit(1);}
        });
        delay.play();
    }
    public static void main(String[] args) {
      try { System.setProperty("novadb.home", java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("."), "focus-").toAbsolutePath().toString()); }
      catch(Exception e){throw new RuntimeException(e);}
      Platform.startup(()->{
         try {app=new Studio();stage=new Stage();app.start(stage);step(0);}
         catch(Throwable e){e.printStackTrace();System.exit(1);}
      });
    }
}


