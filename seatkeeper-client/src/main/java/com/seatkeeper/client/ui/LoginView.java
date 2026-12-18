package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.UserSession;
import com.seatkeeper.client.service.ApiClient;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.function.Consumer;

/**
 * 登录页。错误提示、回车登录、请求中按钮置灰。
 */
public class LoginView extends StackPane {

    private final TextField studentNoField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final Label errorLabel = new Label();
    private final Button loginButton = new Button("登 录");

    public LoginView(ApiClient api, Consumer<UserSession> onSuccess) {
        getStyleClass().add("login-root");

        Label brand = new Label("SeatKeeper");
        brand.getStyleClass().add("brand");
        Label subtitle = new Label("图书馆 / 自习室座位预约 · 学生端");
        subtitle.getStyleClass().add("brand-sub");

        studentNoField.setPromptText("学号");
        studentNoField.getStyleClass().add("input");
        passwordField.setPromptText("密码");
        passwordField.getStyleClass().add("input");

        errorLabel.getStyleClass().add("error-text");
        errorLabel.setWrapText(true);
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        loginButton.getStyleClass().add("primary-btn");
        loginButton.setMaxWidth(Double.MAX_VALUE);
        loginButton.setDefaultButton(true);
        loginButton.setOnAction(event -> submit(api, onSuccess));

        Label hint = new Label("演示账号：20230101 / 123456（张同学）\n20230102 / 123456（李同学）· 20230103 / 123456（王同学）");
        hint.getStyleClass().add("hint-text");
        hint.setWrapText(true);
        hint.setVisible("mock".equals(api.mode()));
        hint.setManaged(hint.isVisible());

        Label mode = new Label("数据源：" + ("rest".equals(api.mode()) ? "真实服务端" : "本地模拟数据"));
        mode.getStyleClass().add("hint-text");

        VBox card = new VBox(14, brand, subtitle, studentNoField, passwordField, errorLabel, loginButton, mode, hint);
        card.getStyleClass().add("login-card");
        card.setMaxWidth(420);
        card.setMaxHeight(Region.USE_PREF_SIZE);
        card.setAlignment(Pos.CENTER_LEFT);

        getChildren().add(card);
        setAlignment(Pos.CENTER);

        javafx.application.Platform.runLater(studentNoField::requestFocus);
    }

    private void submit(ApiClient api, Consumer<UserSession> onSuccess) {
        String studentNo = studentNoField.getText() == null ? "" : studentNoField.getText().trim();
        String password = passwordField.getText() == null ? "" : passwordField.getText();
        if (studentNo.isEmpty() || password.isEmpty()) {
            showError("请输入学号和密码");
            return;
        }
        setBusy(true);
        hideError();
        UiKit.async(() -> api.login(studentNo, password), session -> {
            setBusy(false);
            onSuccess.accept(session);
        }, error -> {
            setBusy(false);
            showError(UiKit.errorText(error));
        });
    }

    private void setBusy(boolean busy) {
        loginButton.setDisable(busy);
        loginButton.setText(busy ? "登录中…" : "登 录");
        studentNoField.setDisable(busy);
        passwordField.setDisable(busy);
    }

    private void showError(String message) {
        errorLabel.setText(message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
    }

    private void hideError() {
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);
    }
}
