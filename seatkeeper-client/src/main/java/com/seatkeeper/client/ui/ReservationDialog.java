package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.service.ApiClient;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 预约确认弹窗。幂等键在弹窗打开时生成一次，按钮请求期间置灰，
 * 保证“连点两次不产生两条预约”。
 */
public final class ReservationDialog {

    private static final int CHECK_IN_MINUTES = 15;

    private ReservationDialog() {
    }

    public static void show(Window owner, ApiClient api, String token,
                            Room room, Seat seat, LocalDate date, Slot slot, Consumer<Reservation> onSuccess) {
        LocalDateTime start = LocalDateTime.of(date, slot.start());
        LocalDateTime deadline = start.plusMinutes(CHECK_IN_MINUTES);
        String idempotencyKey = UUID.randomUUID().toString();

        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle("确认预约");

        Label title = new Label("确认预约");
        title.getStyleClass().add("dialog-title");

        GridPane info = new GridPane();
        info.setHgap(16);
        info.setVgap(10);
        addRow(info, 0, "座位", seat.seatNo());
        addRow(info, 1, "房间", room.name() + " · " + room.floor());
        addRow(info, 2, "日期", date + "（" + slot.label() + "）");
        addRow(info, 3, "签到截止", UiKit.hm(deadline));
        addRow(info, 4, "规则", "开始后 15 分钟内需签到，超时将释放座位并扣 10 分");

        ReservationForm form = new ReservationForm(stage, "确认预约");
        form.confirm.setOnAction(event -> form.submit(
                () -> api.reserve(token, seat.id(), start, idempotencyKey), onSuccess));

        VBox root = new VBox(16, title, info, form.error, form.actions);
        root.getStyleClass().add("dialog-root");
        root.setPadding(new Insets(22));

        Scene scene = new Scene(root, 440, 360);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.setResizable(false);
        stage.showAndWait();
    }

    private static void addRow(GridPane grid, int row, String key, String value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("field-label");
        Label valueLabel = new Label(value);
        valueLabel.getStyleClass().add("field-value");
        valueLabel.setWrapText(true);
        grid.add(keyLabel, 0, row);
        grid.add(valueLabel, 1, row);
    }
}
