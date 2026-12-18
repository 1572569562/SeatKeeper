package com.seatkeeper.client.ui;

import com.seatkeeper.client.model.Reservation;
import com.seatkeeper.client.model.Slot;
import com.seatkeeper.client.service.MockApiClient;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 需要图形环境，运行 mvn -pl seatkeeper-client -Dtest=ReservationDialogsIT test。 */
class ReservationDialogsIT {
    private static Stage owner;

    @BeforeAll
    static void start() throws Exception {
        Platform.startup(() -> Platform.setImplicitExit(false));
        owner = fx(() -> {
            Stage stage = new Stage();
            stage.setScene(new Scene(new StackPane(), 344, 480));
            stage.show();
            return stage;
        });
    }

    @AfterAll
    static void stop() throws Exception {
        fx(() -> {
            owner.close();
            return null;
        });
        Platform.exit();
    }

    @Test
    void bookingAndCheckInAcceptOneSubmissionAndOwnTheirDialogs() throws Exception {
        CountingApi api = new CountingApi();
        String token = api.login("20230101", "123456").token();
        var room = api.listRooms(token).get(0);
        var seat = api.listSeats(token, room.id(), CountingApi.START).get(0);
        CompletableFuture<Reservation> created = new CompletableFuture<>();
        Platform.runLater(() -> ReservationDialog.show(owner, api, token, room, seat,
                CountingApi.START.toLocalDate(), Slot.fixed().get(0), created::complete));
        fx(() -> {
            submitTwice(button(dialog(), "确认预约"));
            return null;
        });
        Reservation reservation = created.get(5, TimeUnit.SECONDS);
        assertEquals(1, api.bookings.get());

        Platform.runLater(() -> ReservationPass.show(owner, reservation));
        fx(() -> {
            Stage pass = dialog();
            assertTrue(pass.getScene().getRoot().lookupAll("*").stream()
                    .anyMatch(node -> node instanceof ImageView view && view.getImage() != null));
            button(pass, "关闭").fire();
            return null;
        });

        CompletableFuture<Boolean> checkedIn = new CompletableFuture<>();
        Platform.runLater(() -> CheckInDialog.show(owner, api, token, reservation, () -> checkedIn.complete(true)));
        fx(() -> {
            Stage stage = dialog();
            TextField field = (TextField) stage.getScene().lookup(".text-field");
            Button confirm = button(stage, "确认签到");
            field.setText("A--01");
            confirm.fire();
            assertTrue(((Label) stage.getScene().lookup(".error-text")).getText().contains("格式"));
            assertEquals(0, api.checkIns.get());
            field.setText(seat.seatNo().toLowerCase());
            submitTwice(confirm);
            return null;
        });
        assertTrue(checkedIn.get(5, TimeUnit.SECONDS));
        assertEquals(1, api.checkIns.get());
        assertEquals(Reservation.Status.CHECKED_IN, api.myReservations(token).get(0).getStatus());
    }

    @Test
    void cancellationDisablesTheCardAndOnlySubmitsOnce() throws Exception {
        CountingApi api = new CountingApi();
        String token = api.login("20230101", "123456").token();
        api.reserve(token, 1, CountingApi.START, "cancel");
        CompletableFuture<Boolean> changed = new CompletableFuture<>();
        MyReservationsPane pane = fx(() -> {
            var panel = new MyReservationsPane(api, token, () -> changed.complete(true));
            owner.setScene(new Scene(new StackPane(panel), 344, 480));
            panel.refresh();
            return panel;
        });
        try {
            api.read.get(5, TimeUnit.SECONDS);
            CompletableFuture<Boolean> disabled = new CompletableFuture<>();
            Platform.runLater(() -> {
                Button cancel = button(owner, "取消预约");
                cancel.fire();
                disabled.complete(cancel.isDisabled());
                cancel.fire();
            });
            fx(() -> {
                button(dialog(), "确认取消").fire();
                return null;
            });
            assertTrue(disabled.get(5, TimeUnit.SECONDS));
            assertTrue(changed.get(5, TimeUnit.SECONDS));
            assertEquals(1, api.cancellations.get());
            assertEquals(Reservation.Status.CANCELLED, api.myReservations(token).get(0).getStatus());
        } finally {
            fx(() -> {
                pane.dispose();
                return null;
            });
        }
    }

    private static void submitTwice(Button button) {
        button.fire();
        assertTrue(button.isDisabled());
        button.fire();
    }

    private static Stage dialog() {
        return Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(stage -> stage.getOwner() == owner).findFirst().orElseThrow();
    }

    private static Button button(Stage stage, String caption) {
        return stage.getScene().getRoot().lookupAll(".button").stream()
                .filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> caption.equals(b.getText())).findFirst().orElseThrow();
    }

    private static <T> T fx(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        Platform.runLater(future);
        return future.get(10, TimeUnit.SECONDS);
    }

    private static final class CountingApi extends MockApiClient {
        static final LocalDateTime START = LocalDateTime.of(2030, 1, 2, 8, 0);
        final AtomicInteger bookings = new AtomicInteger();
        final AtomicInteger checkIns = new AtomicInteger();
        final AtomicInteger cancellations = new AtomicInteger();
        final CompletableFuture<Boolean> read = new CompletableFuture<>();

        CountingApi() {
            super(Clock.fixed(START.atZone(ZONE).toInstant(), ZONE), false);
        }

        @Override
        public Reservation reserve(String token, long seatId, LocalDateTime start, String key) {
            bookings.incrementAndGet();
            return super.reserve(token, seatId, start, key);
        }

        @Override
        public List<Reservation> myReservations(String token) {
            var result = super.myReservations(token);
            Platform.runLater(() -> Platform.runLater(() -> read.complete(true)));
            return result;
        }

        @Override
        public void cancel(String token, long reservationId) {
            cancellations.incrementAndGet();
            super.cancel(token, reservationId);
        }

        @Override
        public Reservation.Status checkIn(String token, long reservationId, String seatCode) {
            checkIns.incrementAndGet();
            return super.checkIn(token, reservationId, seatCode);
        }
    }
}
