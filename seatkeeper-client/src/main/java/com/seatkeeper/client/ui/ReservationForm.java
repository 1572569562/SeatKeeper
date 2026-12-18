package com.seatkeeper.client.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** 预约与签到共享的提交行为。一次只允许一个请求，失败后可重试。 */
final class ReservationForm {
    final Label error = new Label();
    final Button confirm;
    final HBox actions;
    private final Stage stage;
    private final String caption;

    ReservationForm(Stage stage, String caption) {
        this.stage = stage;
        this.caption = caption;
        error.getStyleClass().add("error-text");
        error.setWrapText(true);
        error.setVisible(false);
        error.managedProperty().bind(error.visibleProperty());

        confirm = new Button(caption);
        confirm.getStyleClass().add("primary-btn");
        confirm.setDefaultButton(true);
        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-btn");
        cancel.setCancelButton(true);
        cancel.disableProperty().bind(confirm.disabledProperty());
        cancel.setOnAction(event -> stage.close());
        actions = new HBox(10, UiKit.spacer(), cancel, confirm);
        actions.setAlignment(Pos.CENTER_RIGHT);

        // 防止通过窗口关闭按钮绕过提交锁。会话失效时仍可由主窗口直接隐藏弹窗。
        stage.setOnCloseRequest(event -> {
            if (confirm.isDisabled()) {
                event.consume();
            }
        });
    }

    void showError(String message) {
        error.setText(message);
        error.setVisible(true);
    }

    <T> void submit(Callable<T> request, Consumer<T> onSuccess) {
        if (!stage.isShowing() || confirm.isDisabled()) {
            return;
        }
        confirm.setDisable(true);
        confirm.setText("提交中…");
        error.setVisible(false);
        UiKit.async(request, value -> {
            if (stage.isShowing()) {
                stage.close();
                onSuccess.accept(value);
            }
        }, throwable -> {
            if (stage.isShowing()) {
                confirm.setDisable(false);
                confirm.setText(caption);
                showError(UiKit.errorText(throwable));
            }
        });
    }
}
