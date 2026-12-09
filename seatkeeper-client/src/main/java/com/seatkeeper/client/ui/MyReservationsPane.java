package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.service.ApiClient;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 我的预约：待签到显示倒计时与签到/取消按钮，使用中显示结束时间。
 */
public class MyReservationsPane extends VBox {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ApiClient api;
    private final String token;
    private final Runnable onChange;
    private final VBox cards = new VBox(10);
    private final Label empty = new Label("暂无进行中的预约");
    private final Map<Long, Label> countdownLabels = new HashMap<>();
    private final Timeline ticker;

    private List<Reservation> current = new ArrayList<>();

    public MyReservationsPane(ApiClient api, String token, Runnable onChange) {
        this.api = api;
        this.token = token;
        this.onChange = onChange;

        getStyleClass().add("reservations-pane");
        setPadding(new Insets(18, 16, 18, 12));
        setSpacing(12);

        Label title = new Label("我的预约");
        title.getStyleClass().add("section-title");
        empty.getStyleClass().add("empty-text");

        ScrollPane scroll = new ScrollPane(cards);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("plain-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(title, empty, scroll);

        ticker = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), event -> updateCountdowns()));
        ticker.setCycleCount(Animation.INDEFINITE);
        ticker.play();
    }

    public void dispose() {
        ticker.stop();
    }

    public void refresh() {
        UiKit.async(() -> api.myReservations(token), list -> {
            current = list;
            render();
        }, error -> {
            // 右侧面板静默失败，避免打断主流程；连接状态由主界面统一提示
        });
    }

    private void render() {
        cards.getChildren().clear();
        countdownLabels.clear();

        List<Reservation> active = current.stream().filter(Reservation::isActive).toList();
        empty.setVisible(active.isEmpty());
        empty.setManaged(active.isEmpty());
        toggleVisible(cards, !active.isEmpty());

        for (Reservation reservation : active) {
            cards.getChildren().add(buildCard(reservation));
        }
        updateCountdowns();
    }

    private void toggleVisible(VBox node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private VBox buildCard(Reservation reservation) {
        VBox card = new VBox(6);
        card.getStyleClass().add("reservation-card");

        Label seatNo = new Label(reservation.getSeatNo());
        seatNo.getStyleClass().add("seat-no");
        Label room = new Label(reservation.getRoomName());
        room.getStyleClass().add("room-name");

        Label status = new Label(reservation.getStatus().label());
        status.getStyleClass().add("status-badge");
        if (reservation.getStatus() == Reservation.Status.RESERVED) {
            status.getStyleClass().add("badge-warn");
        } else {
            status.getStyleClass().add("badge-ok");
        }

        HBox head = new HBox(8, seatNo, room, UiKit.spacer(), status);
        head.setAlignment(Pos.CENTER_LEFT);

        String date = reservation.getSlotStart().toLocalDate().toString();
        Label time = new Label(date + "  " + UiKit.hm(reservation.getSlotStart())
                + " - " + UiKit.hm(reservation.getSlotEnd()));
        time.getStyleClass().add("res-time");

        Label countdown = new Label();
        countdown.getStyleClass().add("countdown");
        countdownLabels.put(reservation.getId(), countdown);

        HBox actions = new HBox(8);
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (reservation.getStatus() == Reservation.Status.RESERVED) {
            Button checkIn = new Button("签到");
            checkIn.getStyleClass().add("primary-small");
            checkIn.setOnAction(event -> CheckInDialog.show(getScene().getWindow(), api, token, reservation, () -> {
                onChange.run();
                refresh();
            }));
            actions.getChildren().add(checkIn);
        }
        Button cancel = new Button("取消预约");
        cancel.getStyleClass().add("ghost-small");
        cancel.setOnAction(event -> confirmCancel(reservation));
        actions.getChildren().add(cancel);

        card.getChildren().addAll(head, time, countdown, actions);
        return card;
    }

    private void confirmCancel(Reservation reservation) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "确定取消 " + reservation.getSeatNo() + " 的预约吗？", ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText(null);
        alert.setTitle("取消预约");
        alert.showAndWait().ifPresent(type -> {
            if (type != ButtonType.OK) {
                return;
            }
            UiKit.async(() -> {
                api.cancel(token, reservation.getId());
                return Boolean.TRUE;
            }, done -> {
                onChange.run();
                refresh();
            }, error -> UiKit.toast(getHost(), UiKit.errorText(error), true));
        });
    }

    private javafx.scene.layout.StackPane getHost() {
        return (javafx.scene.layout.StackPane) getScene().getRoot();
    }

    private void updateCountdowns() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        for (Reservation reservation : current) {
            Label label = countdownLabels.get(reservation.getId());
            if (label == null) {
                continue;
            }
            label.getStyleClass().removeAll("countdown-ok", "countdown-danger");
            if (reservation.getStatus() == Reservation.Status.RESERVED) {
                String remaining = UiKit.remaining(reservation.getCheckInDeadline(), now);
                if (remaining == null) {
                    label.setText("已超过签到时间，等待系统释放");
                    label.getStyleClass().add("countdown-danger");
                } else {
                    label.setText("签到倒计时 " + remaining + "（截止 " + UiKit.hm(reservation.getCheckInDeadline()) + "）");
                    label.getStyleClass().add("countdown-ok");
                }
            } else if (reservation.getStatus() == Reservation.Status.CHECKED_IN) {
                label.setText("使用中 · 至 " + UiKit.hm(reservation.getSlotEnd()));
                label.getStyleClass().add("countdown-ok");
            }
        }
    }
}
