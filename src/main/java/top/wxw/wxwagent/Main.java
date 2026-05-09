package top.wxw.wxwagent;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import top.wxw.wxwagent.gui.MainWindow;

/**
 * 应用入口类，负责显示启动页并启动主窗口。
 */
public class Main extends Application {

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage primaryStage) {
        // 启动页
        primaryStage.initStyle(StageStyle.UNDECORATED);
        BorderPane splashRoot = new BorderPane();
        splashRoot.setStyle("-fx-background-color: #f5f5f5; -fx-border-color: #b0b0b0;");

        Label titleLabel = new Label("wxwagent");
        titleLabel.setFont(Font.font("SansSerif", FontWeight.BOLD, 28));
        BorderPane.setAlignment(titleLabel, Pos.CENTER);

        Label statusLabel = new Label("正在启动...");
        statusLabel.setFont(Font.font("SansSerif", 14));
        statusLabel.setTextFill(Color.GRAY);
        BorderPane.setAlignment(statusLabel, Pos.CENTER);

        splashRoot.setCenter(titleLabel);
        splashRoot.setBottom(statusLabel);

        Scene splashScene = new Scene(splashRoot, 360, 180);
        primaryStage.setScene(splashScene);
        primaryStage.show();

        // 后台初始化 MCP，完成后切换主窗口
        MainWindow mainWindow = new MainWindow();
        new Thread(() -> {
            mainWindow.initializeMcp();
            Platform.runLater(() -> {
                primaryStage.hide();
                Stage mainStage = new Stage(StageStyle.DECORATED);
                mainWindow.show(mainStage);
            });
        }, "mcp-init").start();
    }
}
