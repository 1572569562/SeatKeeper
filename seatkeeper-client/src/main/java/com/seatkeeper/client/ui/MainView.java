package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.model.UserSession;
import com.seatkeeper.client.service.ApiClient;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 主界面：顶部用户/信用/通知，左侧楼层与房间，中间座位网格，右侧我的预约，底部连接状态。
 */
public class MainView extends StackPane {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ApiClient api;
    private final UserSession session;
    private final Runnable onLogout;

    private final BorderPane root = new BorderPane();
    private final VBox roomListBox = new VBox(6);
    private final GridPane seatGrid = new GridPane();
    private final ComboBox<Slot> slotBox = new ComboBox<>();
    private final Label roomTitle = new Label("请选择房间");
    private final Label connLabel = new Label("正在连接…");
    private final Label clockLabel = new Label();
    private final Label creditLabel = new Label();
    private final Button notifyButton = new Button("通知");
    private final MyReservationsPane reservationsPane;
    private final Timeline ticker;

    private List<Room> rooms = new ArrayList<>();
    private Room currentRoom;
    private String currentFloor = "1F";
    private int unreadCount = 0;
    private boolean firstUnreadFetch = true;
    private boolean seatsLoading = false;

    public MainView(ApiClient api, UserSession session, Runnable onLogout) {
        this.api = api;
        this.session = session;
        this.onLogout = onLogout;
        this.reservationsPane = new MyReservationsPane(api, session.token(), this::afterReservationChanged);

        getStyleClass().add("main-root");
        getChildren().add(root);
        root.getStyleClass().add("main-pane");
        root.setTop(buildHeader());
        root.setLeft(buildSidebar());
        root.setCenter(buildCenter());
        root.setRight(buildRight());
        root.setBottom(buildStatusBar());

        slotBox.getStyleClass().add("slot-box");
        slotBox.valueProperty().addListener((observable, oldValue, newValue) -> refreshSeats());

        ticker = new Timeline(new KeyFrame(javafx.util.Duration.seconds(5), event -> onTick()));
        ticker.setCycleCount(Animation.INDEFINITE);
        ticker.play();

        loadRooms();
        refreshUnread();
        refreshCredit();
        updateClock();
    }

    public void dispose() {
        ticker.stop();
        reservationsPane.dispose();
    }

    private Region buildHeader() {
        Label brand = new Label("SeatKeeper");
        brand.getStyleClass().add("brand-small");
        Label chip = new Label("学生端");
        chip.getStyleClass().add("chip");
        HBox left = new HBox(10, brand, chip);
        left.setAlignment(Pos.CENTER_LEFT);

        Label user = new Label(session.name() + " · " + session.studentNo());
        user.getStyleClass().add("user-label");
        creditLabel.getStyleClass().add("credit-badge");
        notifyButton.getStyleClass().add("ghost-btn");
        notifyButton.setOnAction(event -> openNotifications());
        Button logout = new Button("退出");
        logout.getStyleClass().add("ghost-btn");
        logout.setOnAction(event -> confirmLogout());

        HBox right = new HBox(12, user, creditLabel, notifyButton, logout);
        right.setAlignment(Pos.CENTER_RIGHT);

        HBox header = new HBox(12, left, UiKit.spacer(), right);
        header.getStyleClass().add("header");
        header.setAlignment(Pos.CENTER_LEFT);
        return header;
    }

    private Region buildSidebar() {
        Label floorTitle = new Label("楼层");
        floorTitle.getStyleClass().add("section-title");

        HBox floors = new HBox(8);
        ToggleGroup group = new ToggleGroup();
        List<ToggleButton> buttons = new ArrayList<>();
        for (String floor : List.of("1F", "2F", "3F")) {
            ToggleButton button = new ToggleButton(floor);
            button.setToggleGroup(group);
            button.getStyleClass().add("floor-btn");
            button.setOnAction(event -> {
                if (!button.isSelected()) {
                    button.setSelected(true);
                    return;
                }
                currentFloor = floor;
                renderRooms();
            });
            buttons.add(button);
            floors.getChildren().add(button);
        }
        buttons.get(0).setSelected(true);

        Label roomTitleLabel = new Label("房间");
        roomTitleLabel.getStyleClass().add("section-title");

        VBox sidebar = new VBox(10, floorTitle, floors, roomTitleLabel, roomListBox);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(196);
        sidebar.setMinWidth(196);
        sidebar.setPadding(new Insets(18, 14, 18, 16));
        VBox.setVgrow(roomListBox, Priority.ALWAYS);
        return sidebar;
    }

    private Region buildCenter() {
        roomTitle.getStyleClass().add("room-title");

        Label slotLabel = new Label("时段");
        slotLabel.getStyleClass().add("field-label");
        Button refresh = new Button("刷新");
        refresh.getStyleClass().add("ghost-btn");
        refresh.setOnAction(event -> refreshSeats());

        HBox toolbar = new HBox(10, roomTitle, UiKit.spacer(), slotLabel, slotBox, refresh);
        toolbar.getStyleClass().add("toolbar");
        toolbar.setAlignment(Pos.CENTER_LEFT);

        seatGrid.setHgap(10);
        seatGrid.setVgap(10);
        seatGrid.setPadding(new Insets(18));
        ScrollPane scroll = new ScrollPane(seatGrid);
        scroll.setFitToWidth(true);
        // 允许中间区域被压缩，否则网格会把右侧“我的预约”挤出窗口
        scroll.setMinWidth(0);
        scroll.getStyleClass().add("seat-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox center = new VBox(toolbar, scroll, buildLegend());
        center.setMinWidth(0);
        center.getStyleClass().add("center-pane");
        return center;
    }

    private Region buildLegend() {
        HBox legend = new HBox(16,
                legendItem("seat-available", "可预约"),
                legendItem("seat-reserved", "已被预约"),
                legendItem("seat-in-use", "使用中"),
                legendItem("seat-disabled", "已停用"));
        legend.getStyleClass().add("legend");
        legend.setAlignment(Pos.CENTER_LEFT);
        return legend;
    }

    private Region legendItem(String styleClass, String text) {
        Region dot = new Region();
        dot.getStyleClass().addAll("legend-dot", styleClass);
        Label label = new Label(text);
        label.getStyleClass().add("legend-text");
        HBox box = new HBox(6, dot, label);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private Region buildRight() {
        reservationsPane.setPrefWidth(344);
        reservationsPane.setMinWidth(344);
        return reservationsPane;
    }

    private Region buildStatusBar() {
        connLabel.getStyleClass().add("conn-label");
        clockLabel.getStyleClass().add("status-text");
        Label mode = new Label(api.mode().equals("rest") ? "REST · 真实服务" : "MOCK · 本地模拟");
        mode.getStyleClass().add("chip-muted");

        HBox bar = new HBox(12, connLabel, UiKit.spacer(), clockLabel, mode);
        bar.getStyleClass().add("status-bar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private Slot defaultSlot(List<Slot> slots) {
        LocalTime now = LocalTime.now(ZONE);
        // 当天所有时段都结束后，默认选中明天第一个时段，避免打开就是已过期时段
        return slots.stream()
                .filter(slot -> slot.end().isAfter(now))
                .findFirst()
                .orElse(slots.get(0));
    }

    /** 座位图对应的日期：当天还有可用时段就用今天，否则用明天 */
    private LocalDate slotDate() {
        LocalTime now = LocalTime.now(ZONE);
        boolean hasUpcoming = Slot.fixed().stream().anyMatch(slot -> slot.end().isAfter(now));
        return hasUpcoming ? LocalDate.now(ZONE) : LocalDate.now(ZONE).plusDays(1);
    }

    private void loadRooms() {
        UiKit.async(api::listRooms, list -> {
            rooms = list;
            renderRooms();
            loadSlots();
        }, error -> {
            setConnected(false);
            UiKit.toast(this, UiKit.errorText(error), true);
        });
    }

    /** 时段以服务端 /api/v1/slots 为准，不在客户端写死 */
    private void loadSlots() {
        LocalDate date = slotDate();
        UiKit.async(() -> api.listSlots(date), slots -> {
            if (slots.isEmpty()) {
                return;
            }
            Slot previous = slotBox.getValue();
            slotBox.getItems().setAll(slots);
            Slot target = previous == null ? defaultSlot(slots) : matchSlot(slots, previous);
            slotBox.setValue(target);
            refreshSeats();
        }, error -> setConnected(false));
    }

    private Slot matchSlot(List<Slot> slots, Slot previous) {
        for (Slot slot : slots) {
            if (slot.start().equals(previous.start())) {
                return slot;
            }
        }
        return defaultSlot(slots);
    }

    private void renderRooms() {
        roomListBox.getChildren().clear();
        List<Room> filtered = rooms.stream().filter(room -> room.floor().equals(currentFloor)).toList();
        if (filtered.isEmpty()) {
            Label empty = new Label("该楼层暂无房间");
            empty.getStyleClass().add("empty-text");
            roomListBox.getChildren().add(empty);
            return;
        }
        for (Room room : filtered) {
            Button button = new Button(room.name());
            button.setMaxWidth(Double.MAX_VALUE);
            button.setAlignment(Pos.CENTER_LEFT);
            button.getStyleClass().add("room-btn");
            if (currentRoom != null && currentRoom.id().equals(room.id())) {
                button.getStyleClass().add("room-btn-active");
            }
            button.setOnAction(event -> selectRoom(room));
            roomListBox.getChildren().add(button);
        }
        Room target = filtered.stream()
                .filter(room -> currentRoom != null && room.id().equals(currentRoom.id()))
                .findFirst()
                .orElse(filtered.get(0));
        selectRoom(target);
    }

    private void selectRoom(Room room) {
        if (room == null) {
            return;
        }
        currentRoom = room;
        roomTitle.setText(room.name() + " · " + room.floor());
        for (int i = 0; i < roomListBox.getChildren().size(); i++) {
            if (roomListBox.getChildren().get(i) instanceof Button button) {
                button.getStyleClass().remove("room-btn-active");
                if (button.getText().equals(room.name())) {
                    button.getStyleClass().add("room-btn-active");
                }
            }
        }
        refreshSeats();
    }

    private void refreshSeats() {
        if (currentRoom == null || seatsLoading || slotBox.getValue() == null) {
            return;
        }
        seatsLoading = true;
        Room room = currentRoom;
        LocalDateTime start = LocalDateTime.of(slotDate(), slotBox.getValue().start());
        UiKit.async(() -> api.listSeats(room.id(), start), seats -> {
            seatsLoading = false;
            setConnected(true);
            renderSeats(room, seats);
        }, error -> {
            seatsLoading = false;
            setConnected(false);
            UiKit.toast(this, UiKit.errorText(error), true);
        });
    }

    private void renderSeats(Room room, List<Seat> seats) {
        seatGrid.getChildren().clear();
        seatGrid.getColumnConstraints().clear();
        seatGrid.getRowConstraints().clear();
        if (seats.isEmpty()) {
            Label empty = new Label("该房间暂无座位数据");
            empty.getStyleClass().add("empty-text");
            seatGrid.add(empty, 0, 0);
            return;
        }
        for (Seat seat : seats) {
            Button cell = new Button(seat.shortNo());
            cell.getStyleClass().addAll("seat-btn", seatStyle(seat.status()));
            cell.setTooltip(new Tooltip(seat.seatNo() + " · " + seat.statusText()));
            cell.setOnAction(event -> handleSeatClick(seat));
            seatGrid.add(cell, seat.col(), seat.row());
        }
    }

    private String seatStyle(Seat.Status status) {
        return switch (status) {
            case AVAILABLE -> "seat-available";
            case RESERVED -> "seat-reserved";
            case IN_USE -> "seat-in-use";
            case DISABLED -> "seat-disabled";
        };
    }

    private void handleSeatClick(Seat seat) {
        Slot slot = slotBox.getValue();
        if (currentRoom == null || slot == null) {
            return;
        }
        switch (seat.status()) {
            case AVAILABLE -> ReservationDialog.show(getScene().getWindow(), api, session.token(),
                    currentRoom, seat, slotDate(), slot, this::afterReserved);
            case RESERVED -> UiKit.toast(this, "该座位已被预约", true);
            case IN_USE -> UiKit.toast(this, "该座位正在使用中", true);
            case DISABLED -> UiKit.toast(this, "该座位已停用", true);
        }
    }

    private void afterReserved(Reservation reservation) {
        UiKit.toast(this, "预约成功：" + reservation.getSeatNo()
                + "，请在 " + UiKit.hm(reservation.getCheckInDeadline()) + " 前签到", false);
        afterReservationChanged();
    }

    private void afterReservationChanged() {
        refreshSeats();
        refreshUnread();
        refreshCredit();
    }

    private void onTick() {
        updateClock();
        try {
            api.maintenance();
        } catch (RuntimeException ignored) {
            // mock 维护失败不影响界面
        }
        reservationsPane.refresh();
        refreshUnread();
        refreshCredit();
    }

    private void updateClock() {
        clockLabel.setText(LocalDateTime.now(ZONE).format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")));
    }

    private void refreshUnread() {
        UiKit.async(() -> {
            String token = session.token();
            long cursor = api.notificationCursor(token);
            List<NotificationItem> history = api.notificationHistory(token);
            long maxKnown = 0;
            for (NotificationItem item : history) {
                maxKnown = Math.max(maxKnown, item.getId());
            }
            boolean stale = cursor > maxKnown;
            if (stale) {
                // 服务端执行过 reset-demo，通知 id 从头开始，旧游标会永远"超前"
                api.resetNotificationCursor(token);
                cursor = 0;
            }
            List<NotificationItem> fresh = stale ? history : api.notifications(token, cursor);
            long confirmed = cursor;
            for (NotificationItem item : fresh) {
                confirmed = Math.max(confirmed, item.getId());
            }
            if (confirmed > cursor) {
                api.confirmNotificationCursor(token, confirmed);
            }
            int unread = (int) history.stream().filter(item -> !item.isRead()).count();
            return new UnreadSnapshot(unread, fresh.size());
        }, snapshot -> {
            int unread = snapshot.unread();
            if (snapshot.fresh() > 0) {
                UiKit.toast(this, firstUnreadFetch ? "补拉到 " + snapshot.fresh() + " 条离线通知"
                        : "收到 " + snapshot.fresh() + " 条新通知", false);
            }
            firstUnreadFetch = false;
            unreadCount = unread;
            notifyButton.setText(unread > 0 ? "通知 · " + unread : "通知");
            notifyButton.getStyleClass().remove("notify-active");
            if (unread > 0) {
                notifyButton.getStyleClass().add("notify-active");
            }
            setConnected(true);
        }, error -> setConnected(false));
    }
    private record UnreadSnapshot(int unread, int fresh) {
    }
    private void refreshCredit() {
        UiKit.async(() -> api.me(session.token()), user -> {
            creditLabel.setText("信用 " + user.credit());
            creditLabel.getStyleClass().removeAll("credit-good", "credit-warn", "credit-bad");
            creditLabel.getStyleClass().add(creditClass(user.credit()));
        }, error -> setConnected(false));
    }

    private String creditClass(int credit) {
        if (credit >= 80) {
            return "credit-good";
        }
        return credit >= 60 ? "credit-warn" : "credit-bad";
    }

    private void setConnected(boolean connected) {
        connLabel.setText(connected ? "● 已连接" : "○ 连接中断，正在重试…");
        connLabel.getStyleClass().removeAll("conn-ok", "conn-error");
        connLabel.getStyleClass().add(connected ? "conn-ok" : "conn-error");
    }

    private void openNotifications() {
        NotificationDrawer.show(getScene().getWindow(), api, session.token(), () -> {
            refreshUnread();
            setConnected(true);
        });
    }

    private void confirmLogout() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "确定退出登录吗？", ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText(null);
        alert.setTitle("退出登录");
        alert.showAndWait().ifPresent(type -> {
            if (type == ButtonType.OK) {
                dispose();
                onLogout.run();
            }
        });
    }
}
