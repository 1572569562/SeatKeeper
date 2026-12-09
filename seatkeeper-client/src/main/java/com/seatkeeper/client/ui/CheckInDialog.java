package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.service.ApiClient;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 签到弹窗：输入座位码 + 实时签到倒计时。座位码与预约座位不一致会被服务端拒绝。
 */
public final class CheckInDialog {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private CheckInDialog() {
    }

    public static void show(Window owner, ApiClient api, String token,
                            Reservation reservation, Runnable onSuccess) {
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle("签到");

        Label title = new Label("座位签到");
        title.getStyleClass().add("dialog-title");

        Label seatInfo = new Label(reservation.getSeatNo() + " · " + reservation.getRoomName()
                + " · " + UiKit.hm(reservation.getSlotStart()) + "-" + UiKit.hm(reservation.getSlotEnd()));
        seatInfo.getStyleClass().add("field-value");

        Label countdown = new Label();
        countdown.getStyleClass().add("countdown");

        TextField seatCode = new TextField();
        seatCode.setPromptText("输入座位码，例如 " + reservation.getSeatNo());
        seatCode.getStyleClass().add("input");
        seatCode.setMaxWidth(Double.MAX_VALUE);

        Label error = new Label();
        error.getStyleClass().add("error-text");
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);

        Button confirm = new Button("确认签到");
        confirm.getStyleClass().add("primary-btn");
        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-btn");
        cancel.setOnAction(event -> stage.close());

        HBox actions = new HBox(10, UiKit.spacer(), cancel, confirm);
        actions.setAlignment(Pos.CENTER_RIGHT);

        confirm.setDefaultButton(true);
        confirm.setOnAction(event -> {
            String code = seatCode.getText() == null ? "" : seatCode.getText().trim();
            if (code.isEmpty()) {
                error.setText("请输入座位码");
                error.setVisible(true);
                error.setManaged(true);
                return;
            }
            confirm.setDisable(true);
            cancel.setDisable(true);
            confirm.setText("签到中…");
            error.setVisible(false);
            error.setManaged(false);
            UiKit.async(() -> api.checkIn(token, reservation.getId(), code), status -> {
                stage.close();
                onSuccess.run();
            }, throwable -> {
                confirm.setDisable(false);
                cancel.setDisable(false);
                confirm.setText("确认签到");
                error.setText(UiKit.errorText(throwable));
                error.setVisible(true);
                error.setManaged(true);
            });
        });

        VBox root = new VBox(14, title, seatInfo, countdown, seatCode, error, actions);
        root.getStyleClass().add("dialog-root");
        root.setPadding(new Insets(22));

        Scene scene = new Scene(root, 440, 340);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.setResizable(false);

        Timeline timeline = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), event -> {
            String remaining = UiKit.remaining(reservation.getCheckInDeadline(), LocalDateTime.now(ZONE));
            if (remaining == null) {
                countdown.setText("已超过签到截止时间，预约将被释放");
                countdown.getStyleClass().remove("countdown-ok");
                if (!countdown.getStyleClass().contains("countdown-danger")) {
                    countdown.getStyleClass().add("countdown-danger");
                }
            } else {
                countdown.setText("剩余签到时间 " + remaining + "（截止 "
                        + UiKit.hm(reservation.getCheckInDeadline()) + "）");
                countdown.getStyleClass().remove("countdown-danger");
                if (!countdown.getStyleClass().contains("countdown-ok")) {
                    countdown.getStyleClass().add("countdown-ok");
                }
            }
        }));
        timeline.setCycleCount(Animation.INDEFINITE);
        timeline.play();
        stage.setOnHidden(event -> timeline.stop());

        stage.showAndWait();
        javafx.application.Platform.runLater(seatCode::requestFocus);
    }
}
