package com.seatkeeper.client.ui;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.seatkeeper.client.model.Reservation;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/** 本地生成预约号二维码，供核对预约使用。签到仍需在座位处输入座位码。 */
final class ReservationPass {
    private static final int SIZE = 216;

    private ReservationPass() {
    }

    static BitMatrix encode(long reservationId) throws WriterException {
        return new QRCodeWriter().encode("SeatKeeper:reservation:" + reservationId,
                BarcodeFormat.QR_CODE, SIZE, SIZE);
    }

    static void show(Window owner, Reservation reservation) {
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle("预约凭证");
        stage.setResizable(false);

        Label seat = new Label(reservation.getRoomName() + " · " + reservation.getSeatNo());
        seat.getStyleClass().add("dialog-title");
        seat.setWrapText(true);
        Label time = new Label(reservation.getSlotStart().toLocalDate() + "  "
                + UiKit.hm(reservation.getSlotStart()) + " – " + UiKit.hm(reservation.getSlotEnd()));
        time.getStyleClass().add("field-value");
        VBox content = new VBox(10, seat, time);
        content.setAlignment(Pos.CENTER);
        content.setPadding(new Insets(22));
        content.setPrefWidth(360);
        content.getStyleClass().add("dialog-root");

        Label reference = new Label("预约号  " + reservation.getId());
        reference.getStyleClass().add("seat-no");
        Label hint = new Label("二维码仅供核对预约号，不能代替签到");
        hint.getStyleClass().add("field-label");
        try {
            BitMatrix matrix = encode(reservation.getId());
            WritableImage image = new WritableImage(SIZE, SIZE);
            PixelWriter pixels = image.getPixelWriter();
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    pixels.setArgb(x, y, matrix.get(x, y) ? 0xff000000 : 0xffffffff);
                }
            }
            ImageView qr = new ImageView(image);
            qr.setAccessibleText("预约号二维码");
            content.getChildren().add(qr);
        } catch (WriterException ex) {
            hint.setText("二维码暂时无法生成，请出示预约号");
        }

        Button close = new Button("关闭");
        close.getStyleClass().add("ghost-btn");
        close.setCancelButton(true);
        close.setOnAction(event -> stage.close());
        content.getChildren().addAll(reference, hint, close);
        Scene scene = new Scene(content);
        UiKit.applyStyles(scene);
        stage.setScene(scene);
        stage.showAndWait();
    }
}
