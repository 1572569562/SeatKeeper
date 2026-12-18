package com.seatkeeper.client.ui;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReservationPassTest {
    @Test
    void qrDecodesToReservationReferenceAlone() throws Exception {
        BitMatrix matrix = ReservationPass.encode(9007199254740993L);
        int width = matrix.getWidth();
        int height = matrix.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                pixels[y * width + x] = matrix.get(x, y) ? 0xff000000 : 0xffffffff;
            }
        }
        RGBLuminanceSource source = new RGBLuminanceSource(width, height, pixels);
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
        assertEquals("SeatKeeper:reservation:9007199254740993", new QRCodeReader().decode(bitmap).getText());
    }
}
