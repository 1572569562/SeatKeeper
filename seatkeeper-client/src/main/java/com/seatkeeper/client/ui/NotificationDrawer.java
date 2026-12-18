package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.NotificationItem;
import com.seatkeeper.client.service.ApiClient;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 通知中心：未读加粗、显示时间、全部标记已读。
 */
public final class NotificationDrawer {

    private NotificationDrawer() {
    }

    public static void show(Window owner, ApiClient api, String token, Runnable onChanged) {
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle("通知中心");

        Label title = new Label("通知中心");
        title.getStyleClass().add("dialog-title");

        Label empty = new Label("暂无通知");
        empty.getStyleClass().add("empty-text");

        ListView<NotificationItem> list = new ListView<>();
        list.getStyleClass().add("notif-list");
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(NotificationItem item, boolean isEmpty) {
                super.updateItem(item, isEmpty);
                if (isEmpty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                Label content = new Label(item.getContent());
                content.setWrapText(true);
                content.getStyleClass().add("notif-text");
                if (!item.isRead()) {
                    content.getStyleClass().add("notif-unread");
                }
                Label time = new Label(UiKit.mdhm(item.getCreatedAt()));
                time.getStyleClass().add("notif-time");
                VBox box = new VBox(4, content, time);
                box.setPadding(new Insets(4, 2, 4, 2));
                // 虚拟列表默认按最长一行计算内容宽度，显式限制宽度才能让长通知折行。
                box.maxWidthProperty().bind(view.widthProperty().subtract(42));
                box.prefWidthProperty().bind(box.maxWidthProperty());
                setGraphic(box);
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        Button markAll = new Button("全部标记已读");
        markAll.getStyleClass().add("ghost-btn");
        Button close = new Button("关闭");
        close.getStyleClass().add("primary-btn");
        close.setOnAction(event -> stage.close());

        Runnable reload = () -> UiKit.async(() -> api.notificationHistory(token), items -> {
            List<NotificationItem> ordered = new ArrayList<>(items);
            ordered.sort(Comparator.comparing(NotificationItem::getCreatedAt).reversed());
            list.setItems(FXCollections.observableArrayList(ordered));
            empty.setVisible(ordered.isEmpty());
            empty.setManaged(ordered.isEmpty());
        }, error -> {
            empty.setText(UiKit.errorText(error));
            empty.setVisible(true);
            empty.setManaged(true);
        });

        markAll.setOnAction(event -> {
            markAll.setDisable(true);
            UiKit.async(() -> {
                api.markNotificationsRead(token);
                return Boolean.TRUE;
            }, done -> {
                markAll.setDisable(false);
                reload.run();
                onChanged.run();
            }, error -> {
                markAll.setDisable(false);
                empty.setText(UiKit.errorText(error));
                empty.setVisible(true);
                empty.setManaged(true);
            });
        });

        HBox footer = new HBox(10, markAll, UiKit.spacer(), close);
        footer.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(12, title, empty, list, footer);
        root.getStyleClass().add("drawer");
        root.setPadding(new Insets(18));

        Scene scene = new Scene(root, 460, 580);
        UiKit.applyStyles(scene);
        stage.setScene(scene);

        reload.run();
        stage.showAndWait();
        onChanged.run();
    }
}
