package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.service.ApiClient;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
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
        seatCode.setPromptText("请输入完整座位码，如 A01 或 A-027");
        seatCode.setAccessibleText("座位码");
        seatCode.getStyleClass().add("input");
        seatCode.setMaxWidth(Double.MAX_VALUE);

        ReservationForm form = new ReservationForm(stage, "确认签到");
        seatCode.disableProperty().bind(form.confirm.disabledProperty());
        form.confirm.setOnAction(event -> {
            String code;
            try {
                code = SeatCode.validate(seatCode.getText(), reservation.getSeatNo());
            } catch (IllegalArgumentException invalid) {
                form.showError(invalid.getMessage());
                seatCode.requestFocus();
                seatCode.selectAll();
                return;
            }
            form.submit(() -> api.checkIn(token, reservation.getId(), code), status -> onSuccess.run());
        });

        VBox root = new VBox(14, title, seatInfo, countdown, seatCode, form.error, form.actions);
        root.getStyleClass().add("dialog-root");
        root.setPadding(new Insets(22));

        Scene scene = new Scene(root, 440, 340);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.setResizable(false);

        Runnable tick = () -> updateCountdown(countdown, reservation);
        Timeline timeline = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), event -> tick.run()));
        timeline.setCycleCount(Animation.INDEFINITE);
        stage.setOnShown(event -> {
            seatCode.requestFocus();
            tick.run();
            timeline.play();
        });
        stage.setOnHidden(event -> timeline.stop());
        stage.showAndWait();
    }

    private static void updateCountdown(Label label, Reservation reservation) {
        LocalDateTime now = LocalDateTime.now(ZONE);
        String remaining = UiKit.remaining(reservation.getCheckInDeadline(), now);
        String deadline = UiKit.hm(reservation.getCheckInDeadline());
        label.getStyleClass().removeAll("countdown-ok", "countdown-danger");
        if (remaining == null) {
            label.setText("已超过签到时间，等待系统释放");
            label.getStyleClass().add("countdown-danger");
        } else if (now.isBefore(reservation.getSlotStart())) {
            label.setText("签到时间 " + UiKit.mdhm(reservation.getSlotStart()) + " – " + deadline);
        } else {
            label.setText("剩余签到时间 " + remaining + "（截止 " + deadline + "）");
            label.getStyleClass().add("countdown-ok");
        }
    }
}
