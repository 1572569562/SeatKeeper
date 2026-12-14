package com.seatkeeper.client;

import com.seatkeeper.client.config.AppConfig;
import com.seatkeeper.client.model.UserSession;
import com.seatkeeper.client.service.ApiClient;
import com.seatkeeper.client.service.MockApiClient;
import com.seatkeeper.client.service.RestApiClient;
import com.seatkeeper.client.ui.LoginView;
import com.seatkeeper.client.ui.MainView;
import com.seatkeeper.client.ui.UiKit;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;

/**
 * 学生端启动入口。
 * api.mode=mock 用本地模拟数据（后端未就绪时照样能跑）；
 * api.mode=rest 连真实预约服务，地址由 -Dapi.baseUrl 或 client.properties 指定。
 */
public class SeatKeeperApp extends Application {

    private Stage stage;
    private ApiClient api;
    private MainView mainView;

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        AppConfig config = AppConfig.load();
        this.api = config.isRestMode()
                ? new RestApiClient(config.getApiBaseUrl(), config.getGatewayBaseUrl(), config.isGatewayEnabled())
                : new MockApiClient();

        stage.setTitle("SeatKeeper 学生端");
        stage.setMinWidth(800);
        stage.setMinHeight(560);
        showLogin();
        stage.show();
    }

    private void showLogin() {
        if (mainView != null) {
            mainView.dispose();
            mainView = null;
        }
        LoginView loginView = new LoginView(api, this::showMain);
        double width = fitWidth(960);
        double height = fitHeight(640);
        Scene scene = new Scene(loginView, width, height);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.setWidth(width);
        stage.setHeight(height);
        stage.centerOnScreen();
    }

    private void showMain(UserSession session) {
        mainView = new MainView(api, session, this::showLogin);
        double width = fitWidth(1280);
        double height = fitHeight(820);
        Scene scene = new Scene(mainView, width, height);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.setWidth(width);
        stage.setHeight(height);
        stage.centerOnScreen();
    }

    /** 小屏幕机器上不超出可视区域，避免右侧面板被裁掉 */
    private double fitWidth(double preferred) {
        return Math.max(800, Math.min(preferred, javafx.stage.Screen.getPrimary().getVisualBounds().getWidth() - 24));
    }

    private double fitHeight(double preferred) {
        return Math.max(560, Math.min(preferred, javafx.stage.Screen.getPrimary().getVisualBounds().getHeight() - 48));
    }

    public static void main(String[] args) {
        launch(args);
    }
}
