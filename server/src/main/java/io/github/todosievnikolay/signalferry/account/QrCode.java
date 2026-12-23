package io.github.todosievnikolay.signalferry.account;

import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

/**
 * A QR code as the path of an SVG image, one unit per module. It becomes part of the page: an image with an address of
 * its own would need a place where the secret waits for the second request.
 *
 * @param size width and height, including the empty border that scanners need
 */
public record QrCode(int size, String path) {

    private static final int BORDER = 4;

    static QrCode of(String text) {
        ByteMatrix matrix;
        try {
            matrix = Encoder.encode(text, ErrorCorrectionLevel.M).getMatrix();
        } catch (WriterException e) {
            throw new IllegalArgumentException("too long for a QR code", e);
        }
        StringBuilder path = new StringBuilder();
        for (int y = 0; y < matrix.getHeight(); y++) {
            for (int x = 0; x < matrix.getWidth(); x++) {
                int start = x;
                while (x < matrix.getWidth() && matrix.get(x, y) == 1) {
                    x++;
                }
                if (x > start) {
                    int width = x - start;
                    path.append('M').append(start + BORDER).append(' ').append(y + BORDER)
                            .append('h').append(width).append("v1h-").append(width).append('z');
                }
            }
        }
        return new QrCode(matrix.getWidth() + 2 * BORDER, path.toString());
    }
}
