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
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.time.LocalDateTime;
import java.time.ZoneId;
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

    private final ReservationRequests requests = new ReservationRequests();
    private List<Reservation> current = List.of();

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
        requests.dispose();
    }

    public void refresh() {
        if (!requests.beginRefresh()) {
            return;
        }
        UiKit.async(() -> api.myReservations(token), this::finishRefresh, error -> finishRefresh(null));
    }

    private void finishRefresh(List<Reservation> list) {
        // 网络错误保留现有卡片，等待下一次刷新。
        if (requests.endRefresh() && list != null) {
            current = list;
            render();
        }
        if (requests.needsRefresh()) {
            refresh();
        }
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

        Button pass = new Button("预约凭证");
        pass.getStyleClass().add("ghost-small");
        pass.setOnAction(event -> ReservationPass.show(getScene().getWindow(), reservation));
        HBox actions = new HBox(8, pass, UiKit.spacer());
        actions.setAlignment(Pos.CENTER_LEFT);
        if (reservation.getStatus() == Reservation.Status.RESERVED) {
            Button cancel = new Button("取消预约");
            cancel.getStyleClass().add("ghost-small");
            cancel.setOnAction(event -> confirmCancel(reservation, cancel));
            Button checkIn = new Button("签到");
            checkIn.getStyleClass().add("primary-small");
            checkIn.setOnAction(event -> checkIn(reservation));
            actions.getChildren().addAll(cancel, checkIn);
        }

        card.getChildren().addAll(head, time, countdown, actions);
        return card;
    }

    private void checkIn(Reservation reservation) {
        if (!requests.beginAction()) {
            return;
        }
        try {
            CheckInDialog.show(getScene().getWindow(), api, token, reservation,
                    () -> reservation.setStatus(Reservation.Status.CHECKED_IN));
        } finally {
            // showAndWait 返回时用户已签到、关闭弹窗或退出登录。
            finishAction(reservation, null);
        }
    }

    private void confirmCancel(Reservation reservation, Button cancel) {
        if (!requests.beginAction()) {
            return;
        }
        ButtonType keep = new ButtonType("保留预约", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType confirm = new ButtonType("确认取消", ButtonBar.ButtonData.OK_DONE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                reservation.getRoomName() + " · " + UiKit.mdhm(reservation.getSlotStart()) + " – "
                        + UiKit.hm(reservation.getSlotEnd()) + "\n取消后将释放座位。", keep, confirm);
        alert.initOwner(getScene().getWindow());
        alert.setHeaderText("取消 " + reservation.getSeatNo() + " 的预约？");
        alert.setTitle("取消预约");
        if (alert.showAndWait().orElse(keep) != confirm) {
            finishAction(reservation, null);
            return;
        }

        cards.setDisable(true);
        cancel.setText("取消中…");
        UiKit.async(() -> {
            api.cancel(token, reservation.getId());
            return Reservation.Status.CANCELLED;
        }, status -> {
            reservation.setStatus(status);
            finishAction(reservation, null);
        }, error -> {
            cancel.setText("取消预约");
            finishAction(reservation, error);
        });
    }

    private void finishAction(Reservation reservation, Throwable error) {
        if (!requests.endAction()) {
            return;
        }
        cards.setDisable(false);
        if (error != null && getScene() != null && getScene().getRoot() instanceof StackPane host) {
            UiKit.toast(host, UiKit.errorText(error), true);
        }
        if (reservation.getStatus() == Reservation.Status.RESERVED) {
            refresh();
        } else {
            // 先反映服务端刚确认的状态，再由主界面一并刷新座位、预约及通知。
            render();
            onChange.run();
        }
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
                } else if (now.isBefore(reservation.getSlotStart())) {
                    label.getStyleClass().add("countdown-ok");
                    label.setText("签到时间 " + UiKit.hm(reservation.getSlotStart()) + " – "
                            + UiKit.hm(reservation.getCheckInDeadline()));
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
