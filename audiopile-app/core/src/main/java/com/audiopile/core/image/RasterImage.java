package com.audiopile.core.image;

import java.io.IOException;
/** Decoded picture as packed 0xRRGGBB pixels, with the one operation cover art needs: a centered square crop. */
final class RasterImage {
    static final int MAX_SIDE = 16_384;
    static final long MAX_PIXELS = 8_000_000L;

    private final int width;
    private final int height;
    private final int[] pixels;

    RasterImage(int width, int height) throws IOException {
        requireValidSize(width, height);
        this.width = width;
        this.height = height;
        this.pixels = new int[width * height];
    }

    static void requireValidSize(int width, int height) throws IOException {
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE || (long) width * height > MAX_PIXELS) {
            throw new IOException("The cover art dimensions are invalid.");
        }
    }

    int width() { return width; }

    int height() { return height; }

    int rgb(int x, int y) { return pixels[y * width + x]; }

    void setRgb(int x, int y, int red, int green, int blue) {
        pixels[y * width + x] = red << 16 | green << 8 | blue;
    }

    /** Crop the centered square and shrink it to size by averaging the source pixels behind each output pixel.
     * Pictures smaller than the target are enlarged by repeating pixels.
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

    private static int span(int from, int origin, int side, int index, int size) {
        int to = origin + (int) (((long) (index + 1) * side + size - 1) / size);
        return Math.min(origin + side, Math.max(from + 1, to));
    }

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
