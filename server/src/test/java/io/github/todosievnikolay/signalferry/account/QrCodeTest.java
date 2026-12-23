package io.github.todosievnikolay.signalferry.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class QrCodeTest {

    private static final int SCALE = 4;

    /** Draws the path the way a browser does and reads the picture the way a phone does. */
    static String read(QrCode code) {
        int width = code.size() * SCALE;
        int[] pixels = new int[width * width];
        Arrays.fill(pixels, 0xffffff);
        Matcher run = Pattern.compile("M(\\d+) (\\d+)h(\\d+)v1h-\\3z").matcher(code.path());
        int end = 0;
        while (run.find()) {
            assertThat(run.start()).isEqualTo(end);
            end = run.end();
            int left = Integer.parseInt(run.group(1)) * SCALE;
            int top = Integer.parseInt(run.group(2)) * SCALE;
            for (int y = top; y < top + SCALE; y++) {
                Arrays.fill(pixels, y * width + left, y * width + left + Integer.parseInt(run.group(3)) * SCALE, 0);
            }
        }
        assertThat(end).isEqualTo(code.path().length());
        try {
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(
                    new RGBLuminanceSource(width, width, pixels)))).getText();
        } catch (Exception e) {
            throw new AssertionError("a phone could not read this code", e);
        }
    }

    @Test
    void aPhoneCanReadIt() {
        String text = "otpauth://totp/SignalFerry:somebody.with.a.long.name%40example.com?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=SignalFerry";

        assertThat(read(QrCode.of(text))).isEqualTo(text);
    }
}
