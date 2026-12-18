package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.ApiException;
import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

import java.net.URL;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 界面公共能力：后台调用、统一错误文案、轻提示、样式表。
 */
public final class UiKit {

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "seatkeeper-api");
        thread.setDaemon(true);
        return thread;
    });

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter MM_DD_HH_MM = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private UiKit() {
    }

    /** 把阻塞调用丢到后台线程，结果回到 FX 线程回调，避免界面卡住 */
    public static <T> void async(Callable<T> work, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        POOL.submit(() -> {
            try {
                T value = work.call();
                Platform.runLater(() -> onSuccess.accept(value));
            } catch (Throwable error) {
                Platform.runLater(() -> onError.accept(error));
            }
        });
    }

    public static void applyStyles(Scene scene) {
        URL css = UiKit.class.getResource("/com/seatkeeper/client/app.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
    }

    /** 错误码 → 用户能看懂的中文。文案与验收演示直接相关，集中在这里改。 */
    public static String errorText(Throwable throwable) {
        if (throwable instanceof ApiException error) {
            return switch (error.getCode()) {
                case "UNAUTHORIZED" -> "学号或密码错误，请重新输入";
                case "SEAT_TAKEN" -> "该座位已被预约，请换一个座位";
                case "LIMIT_EXCEEDED" -> "最多同时预约 2 个座位";
                case "SEAT_CODE_MISMATCH" -> "座位码与预约座位不一致，请核对后重试";
                case "CHECKIN_WINDOW" -> "不在签到时间窗口内";
                case "SLOT_INVALID" -> "该时段不存在或已不可预约，请重新选择";
                case "CREDIT_RESTRICTED" -> "信用受限期间不能预约";
                case "TOKEN_INVALID" -> "登录已失效，请重新登录";
                case "IDEMPOTENCY_CONFLICT" -> "相同请求已提交过，请刷新后重试";
                case "DATABASE_UNAVAILABLE" -> "服务暂时不可用，请稍后重试";
                case "INVALID_STATE" -> "该预约已过期或已取消";
                case "SEAT_DISABLED" -> "该座位已停用，不能预约";
                case "SEAT_NOT_FOUND" -> "座位不存在，请刷新后重试";
                case "FORBIDDEN" -> "没有权限执行该操作";
                case "NOT_FOUND" -> "数据不存在，请刷新后重试";
                case "NETWORK" -> "无法连接预约服务，请检查网络或服务地址";
                default -> {
                    String message = error.getMessage();
                    yield message == null || message.isBlank() ? "操作失败，请稍后重试" : message;
                }
            };
        }
        String message = throwable.getMessage();
        return "操作失败：" + (message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message);
    }

    public static void toast(StackPane host, String message, boolean error) {
        if (host == null) {
            return;
        }
        host.getChildren().removeIf(node -> node.getStyleClass().contains("toast"));
        Label toast = new Label(message);
        toast.getStyleClass().addAll("toast", error ? "toast-error" : "toast-ok");
        toast.setWrapText(true);
        toast.setMaxWidth(620);
        toast.setMouseTransparent(true);
        StackPane.setAlignment(toast, Pos.BOTTOM_CENTER);
        StackPane.setMargin(toast, new Insets(0, 24, 56, 24));
        host.getChildren().add(toast);

        FadeTransition fade = new FadeTransition(Duration.millis(1800), toast);
        fade.setDelay(Duration.millis(1600));
        fade.setFromValue(1.0);
        fade.setToValue(0.0);
        fade.setOnFinished(event -> host.getChildren().remove(toast));
        fade.play();
    }

    public static Region spacer() {
        Region region = new Region();
        HBox.setHgrow(region, Priority.ALWAYS);
        return region;
    }

    public static String hm(LocalTime time) {
        return time == null ? "--:--" : time.format(HH_MM);
    }

    public static String hm(LocalDateTime time) {
        return time == null ? "--:--" : time.format(HH_MM);
    }

    public static String mdhm(LocalDateTime time) {
        return time == null ? "-" : time.format(MM_DD_HH_MM);
    }

    /** 剩余时间格式化成 mm:ss；已超时返回 null */
    public static String remaining(LocalDateTime deadline, LocalDateTime now) {
        if (deadline == null || now == null || now.isAfter(deadline)) {
            return null;
        }
        long seconds = java.time.Duration.between(now, deadline).getSeconds();
        return String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    public static List<String> demoAccounts() {
        return List.of("20230101 / 123456（张同学）", "20230102 / 123456（李同学）", "20230103 / 123456（王同学）");
    }
}
