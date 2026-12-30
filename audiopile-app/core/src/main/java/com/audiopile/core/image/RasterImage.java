package com.audiopile.core.image;

import java.io.IOException;
/** Decoded cover art as an in-memory grid of packed 0xRRGGBB pixels (no alpha). It enforces the size limits that
 * protect against decompression bombs and provides the one operation cover art needs: a centered square
 * crop with scaling.
 */
final class RasterImage {
    /** Longest accepted width or height in pixels. */
    static final int MAX_SIDE = 16_384;
    /** Largest accepted pixel count, which caps the {@code int[]} allocation at about 32 MB. */
    static final long MAX_PIXELS = 8_000_000L;

    private final int width;
    private final int height;
    private final int[] pixels;

    /** Allocates a black picture after validating the dimensions, so decoders can size it from untrusted headers. */
    RasterImage(int width, int height) throws IOException {
        requireValidSize(width, height);
        this.width = width;
        this.height = height;
        this.pixels = new int[width * height];
    }

    /** Rejects non-positive sizes, sides above {@link #MAX_SIDE} and areas above {@link #MAX_PIXELS}; the area is
     * multiplied as a {@code long} so a huge width times height cannot overflow into a small valid value.
     */
    static void requireValidSize(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || (long) width * height > MAX_PIXELS) {
            throw new IOException("The cover art dimensions are invalid.");
        }
    }

    int width() { return width; }

    int height() { return height; }

    int rgb(int x, int y) { return pixels[y * width + x]; }

    /** Stores a pixel packed as red in bits 16-23, green in 8-15, blue in 0-7; callers pass components already in 0..255. */
    void setRgb(int x, int y, int red, int green, int blue) {
        pixels[y * width + x] = red << 16 | green << 8 | blue;
    }

    /** Crops the largest centered square (side = shorter edge) and resamples it to size x size with a box filter:
     * each output pixel averages the source rectangle it covers. Pictures smaller than the target are enlarged
     * because {@link #span} always yields at least one source pixel, which repeats pixels.
     */
    RasterImage centeredSquare(int size) throws IOException {
        int side = Math.min(width, height);
        int left = (width - side) / 2;
        int top = (height - side) / 2;
        RasterImage square = new RasterImage(size, size);
        for (int y = 0; y < size; y++) {
            int fromY = top + (int) ((long) y * side / size);
            int toY = span(fromY, top, side, y, size);
            for (int x = 0; x < size; x++) {
                int fromX = left + (int) ((long) x * side / size);
                int toX = span(fromX, left, side, x, size);
                square.pixels[y * size + x] = average(fromX, toX, fromY, toY);
            }
        }
        return square;
    }

    /** Returns the exclusive end of the source range for output index: ceil((index+1)*side/size) relative to the
     * crop origin, forced to be at least from+1 (never empty) and at most the crop edge. Uses long math to avoid overflow.
     */
    private static int span(int from, int origin, int side, int index, int size) {
        int to = origin + (int) (((long) (index + 1) * side + size - 1) / size);
        return Math.min(origin + side, Math.max(from + 1, to));
    }

    /** Sums each color channel separately over the half-open rectangle and divides by the pixel count
     * (integer truncation); averaging per channel avoids mixing bits of the packed value. The rectangle is never empty.
     */
    private int average(int fromX, int toX, int fromY, int toY) {
        long red = 0;
        long green = 0;
        long blue = 0;
        for (int y = fromY; y < toY; y++) {
            for (int x = fromX; x < toX; x++) {
                int pixel = pixels[y * width + x];
                red += pixel >> 16 & 0xFF;
                green += pixel >> 8 & 0xFF;
                blue += pixel & 0xFF;
            }
        }
        long count = (long) (toX - fromX) * (toY - fromY);
        return (int) (red / count) << 16 | (int) (green / count) << 8 | (int) (blue / count);
    }
}
