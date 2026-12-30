package com.audiopile.core.image;

import java.io.IOException;
/** Turns any supported downloaded cover art (JPEG or PNG) into the small square JPEG stored in audio files.
 * Pure Java, so every platform produces the same result without a graphics framework.
 */
public final class CoverArtResizer {
    /** Edge length in pixels of the square output picture. */
    public static final int SIZE = 256;
    /** Upper bound on the encoded JPEG so tag frames and boxes holding it stay small. */
    public static final int MAX_BYTES = 128 * 1024;
    private static final int JPEG_QUALITY = 85;

    private CoverArtResizer() {}

    /** Detects PNG by signature (everything else is treated as JPEG), decodes it, center-crops to a square,
     * scales to {@link #SIZE} and re-encodes as JPEG quality 85. Unsupported, damaged or oversized results
     * (including decoder index/array-size faults on truncated data) fail with an {@link IOException};
     * the caller skips the cover art.
     */
    public static byte[] normalize(byte[] image) throws IOException {
        try {
            RasterImage decoded = PngDecoder.matches(image) ? PngDecoder.decode(image) : JpegDecoder.decode(image);
            byte[] jpeg = JpegEncoder.encode(decoded.centeredSquare(SIZE), JPEG_QUALITY);
            if (jpeg.length > MAX_BYTES) throw new IOException("The normalized cover art is too large.");
            return jpeg;
        } catch (IndexOutOfBoundsException | NegativeArraySizeException malformed) {
            throw new IOException("The cover art image is invalid.");
        }
    }
}
