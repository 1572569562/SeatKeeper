package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Room;
import com.seatkeeper.client.model.Seat;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.model.UserSession;
import com.seatkeeper.client.service.ApiClient;
import com.seatkeeper.client.service.NotificationFeed;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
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
    private final Label notificationStatus = new Label();
    private final Label slotLabel = new Label("时段");
    private final HBox floors = new HBox(8);
    private final NotificationFeed feed;
    private final SeatMapState seatMap = new SeatMapState();
    private SeatMapState.Key displayedKey;
    private List<Seat> displayed;
    private LocalDate slotDate;
    private boolean loadingCatalog;
    private boolean disposed;
    private final Label clockLabel = new Label();
    private final Label creditLabel = new Label();
    private final Button notifyButton = new Button("通知");
    private final MyReservationsPane reservationsPane;
    private final Timeline ticker;

    private List<Room> rooms = new ArrayList<>();
    private Room currentRoom;
    private String currentFloor = "1F";

    public MainView(ApiClient api, UserSession session, String gateway, Runnable onLogout) {
        this.api = api;
        this.session = session;
        this.onLogout = onLogout;
        feed = new NotificationFeed(api, session, gateway, Platform::runLater, this::onNotifications,
                error -> notificationStatus.setText("通知连接中断，正在重试…"));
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

        loadCatalog();
        feed.start();
        reservationsPane.refresh();
        refreshCredit();
        updateClock();
    }

    public void dispose() {
        disposed = true;
        ticker.stop();
        feed.close();
        seatMap.invalidate();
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

    private void renderFloors() {
        floors.getChildren().clear();
        ToggleGroup group = new ToggleGroup();
        List<String> names = rooms.stream().map(Room::floor).distinct().toList();
        if (!names.isEmpty() && !names.contains(currentFloor)) currentFloor = names.get(0);
        for (String floor : names) {
            ToggleButton button = new ToggleButton(floor);
            button.setToggleGroup(group);
            button.setSelected(floor.equals(currentFloor));
            button.getStyleClass().add("floor-btn");
            button.setOnAction(event -> {
                button.setSelected(true);
                currentFloor = floor;
                renderRooms();
            });
            floors.getChildren().add(button);
        }
    }

    private Region buildCenter() {
        roomTitle.getStyleClass().add("room-title");

        slotLabel.getStyleClass().add("field-label");
        Button refresh = new Button("刷新");
        refresh.getStyleClass().add("ghost-btn");
        refresh.setOnAction(event -> {
            if (currentRoom == null || slotBox.getValue() == null) loadCatalog();
            else refreshSeats();
        });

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

        notificationStatus.getStyleClass().add("status-text");
        HBox bar = new HBox(12, connLabel, notificationStatus, UiKit.spacer(), clockLabel, mode);
        bar.getStyleClass().add("status-bar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private record Catalog(List<Room> rooms, SeatMapState.Schedule schedule) {}

    private void loadCatalog() {
        if (disposed || loadingCatalog) return;
        loadingCatalog = true;
        seatMap.invalidate();
        seatGrid.setDisable(true);
        UiKit.async(() -> new Catalog(api.listRooms(session.token()),
                SeatMapState.schedule(LocalDateTime.now(ZONE), date -> api.listSlots(session.token(), date))),
                catalog -> {
                    if (disposed) return;
                    Slot previous = slotBox.getValue();
                    LocalDate previousDate = slotDate;
                    rooms = catalog.rooms();
                    slotDate = catalog.schedule().date();
                    slotLabel.setText(slotDate.getMonthValue() + "月" + slotDate.getDayOfMonth() + "日");
                    slotBox.getItems().setAll(catalog.schedule().slots());
                    if (previous != null && slotDate.equals(previousDate) && slotBox.getItems().contains(previous)) {
                        slotBox.setValue(previous);
                    } else {
                        slotBox.getSelectionModel().selectFirst();
                    }
                    loadingCatalog = false;
                    renderFloors();
                    renderRooms();
                    if (rooms.isEmpty() || slotBox.getValue() == null) {
                        showSeatMessage(rooms.isEmpty() ? "暂无房间" : "今明两天暂无可预约时段");
                    }
                    setConnected(true);
                }, error -> {
                    loadingCatalog = false;
                    if (disposed) return;
                    setConnected(false);
                    UiKit.toast(this, UiKit.errorText(error), true);
                });
    }

    private void renderRooms() {
        roomListBox.getChildren().clear();
        List<Room> filtered = rooms.stream().filter(room -> room.floor().equals(currentFloor)).toList();
        if (filtered.isEmpty()) {
            currentRoom = null;
            roomTitle.setText("暂无房间");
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
        Slot slot = slotBox.getValue();
        if (disposed || loadingCatalog || currentRoom == null || slot == null) return;
        LocalDateTime start = slotDate.atTime(slot.start());
        if (!start.isAfter(LocalDateTime.now(ZONE))) {
            seatMap.invalidate();
            seatGrid.setDisable(true);
            loadCatalog();
            return;
        }
        var request = seatMap.begin(currentRoom.id(), start);
        if (request == null) return;
        if (!request.key().equals(displayedKey)) seatGrid.setDisable(true);
        if (request.cached() != null) {
            renderSeats(request.cached());
        } else if (displayed == null || !request.key().equals(displayedKey)) {
            showSeatMessage("正在加载座位…");
        }
        displayedKey = request.key();
        UiKit.async(() -> api.listSeats(session.token(), request.key().room(), start), seats -> {
            if (disposed || !seatMap.complete(request, seats)) return;
            setConnected(true);
            seatGrid.setDisable(false);
            renderSeats(seats);
        }, error -> {
            if (disposed || !seatMap.finish(request)) return;
            setConnected(false);
            if (displayed == null) showSeatMessage("暂时无法加载座位，请刷新重试");
            seatGrid.setDisable(true);
            UiKit.toast(this, UiKit.errorText(error), true);
        });
    }

    private void showSeatMessage(String message) {
        displayed = null;
        seatGrid.getChildren().clear();
        seatGrid.add(new Label(message), 0, 0);
    }

    private void renderSeats(List<Seat> seats) {
        if (seats.equals(displayed)) return;
        displayed = seats;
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
        if (disposed || currentRoom == null || slot == null) {
            return;
        }
        if (!slotDate.atTime(slot.start()).isAfter(LocalDateTime.now(ZONE))) {
            refreshSeats();
            return;
        }
        switch (seat.status()) {
            case AVAILABLE -> ReservationDialog.show(getScene().getWindow(), api, session.token(),
                    currentRoom, seat, slotDate, slot, this::afterReserved);
            case RESERVED -> UiKit.toast(this, "该座位已被预约", true);
            case IN_USE -> UiKit.toast(this, "该座位正在使用中", true);
            case DISABLED -> UiKit.toast(this, "该座位已停用", true);
        }
    }

    private void afterReserved(Reservation reservation) {
        if (disposed) return;
        UiKit.toast(this, "预约成功：" + reservation.getSeatNo()
                + "，请在 " + UiKit.hm(reservation.getCheckInDeadline()) + " 前签到", false);
        afterReservationChanged();
    }

    private void afterReservationChanged() {
        if (disposed) return;
        seatMap.invalidate();
        seatGrid.setDisable(true);
        refreshSeats();
        reservationsPane.refresh();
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
        if (currentRoom == null || slotBox.getValue() == null
                || !slotDate.atTime(slotBox.getItems().get(0).start()).isAfter(LocalDateTime.now(ZONE))) {
            loadCatalog();
        } else {
            refreshSeats();
        }
        refreshCredit();
    }

    private void updateClock() {
        clockLabel.setText(LocalDateTime.now(ZONE).format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")));
    }

    private void onNotifications(NotificationFeed.Update update) {
        notificationStatus.setText(update.status());
        int count = update.fresh().size();
        if (count > 0) {
            String text = update.initial() ? "补拉到 " + count + " 条离线通知"
                    : count == 1 ? update.fresh().get(0).getContent() : "收到 " + count + " 条新通知";
            UiKit.toast(this, text, false);
        }
        notifyButton.setText(update.unread() > 0 ? "通知 · " + update.unread() : "通知");
        notifyButton.getStyleClass().remove("notify-active");
        if (update.unread() > 0) notifyButton.getStyleClass().add("notify-active");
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
        NotificationDrawer.show(getScene().getWindow(), api, session.token(), feed::refresh);
    }

    private void confirmLogout() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "确定退出登录吗？", ButtonType.OK, ButtonType.CANCEL);
        alert.initOwner(getScene().getWindow());
        alert.setHeaderText(null);
        alert.setTitle("退出登录");
        alert.showAndWait().ifPresent(type -> {
            if (!disposed && type == ButtonType.OK) {
                onLogout.run();
            }
        });
    }
}
