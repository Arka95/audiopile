package com.audiopile.core.image;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
/** Decodes non-interlaced 8-bit PNGs (gray, gray+alpha, RGB, RGBA, palette); transparency is composited on black. */
final class PngDecoder {
    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final int GRAY = 0;
    private static final int RGB = 2;
    private static final int PALETTE = 3;
    private static final int GRAY_ALPHA = 4;
    private static final int RGBA = 6;

    private PngDecoder() {}

    static boolean matches(byte[] data) {
        if (data.length < SIGNATURE.length) return false;
        for (int index = 0; index < SIGNATURE.length; index++) {
            if (data[index] != SIGNATURE[index]) return false;
        }
        return true;
    }

    static RasterImage decode(byte[] data) throws IOException {
        int width = 0;
        int height = 0;
        int colorType = -1;
        byte[] palette = new byte[0];
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        int position = SIGNATURE.length;
        while (position + 12 <= data.length) {
            long length = unsignedInt(data, position);
            String type = new String(data, position + 4, 4, StandardCharsets.ISO_8859_1);
            int start = position + 8;
            if (length > data.length - start - 4L) throw new IOException("The PNG data is truncated.");
            int size = (int) length;
            if (type.equals("IHDR")) {
                if (size < 13) throw new IOException("The PNG header is invalid.");
                width = (int) unsignedInt(data, start);
                height = (int) unsignedInt(data, start + 4);
                colorType = data[start + 9] & 0xFF;
                if (data[start + 8] != 8 || data[start + 10] != 0 || data[start + 11] != 0 || data[start + 12] != 0) {
                    throw new IOException("This PNG encoding is not supported.");
                }
            } else if (type.equals("PLTE")) {
                palette = Arrays.copyOfRange(data, start, start + size);
            } else if (type.equals("IDAT")) {
                compressed.write(data, start, size);
            } else if (type.equals("IEND")) {
                break;
            }
            position = start + size + 4;
        }
        int samples = samplesPerPixel(colorType);
        RasterImage.requireValidSize(width, height);
        byte[] raw = inflate(compressed.toByteArray(), (long) height * (width * samples + 1));
        return unfilter(raw, width, height, colorType, samples, palette);
    }

    private static int samplesPerPixel(int colorType) throws IOException {
        return switch (colorType) {
            case GRAY, PALETTE -> 1;
            case GRAY_ALPHA -> 2;
            case RGB -> 3;
            case RGBA -> 4;
            default -> throw new IOException("This PNG encoding is not supported.");
        };
    }

    private static byte[] inflate(byte[] compressed, long expected) throws IOException {
        byte[] raw = new byte[(int) expected];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            int total = 0;
            while (total < raw.length) {
                int count = inflater.inflate(raw, total, raw.length - total);
                if (count == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break;
                total += count;
            }
            if (total < raw.length) throw new IOException("The PNG pixel data is truncated.");
            return raw;
        } catch (DataFormatException invalid) {
            throw new IOException("The PNG pixel data is invalid.");
        } finally {
            inflater.end();
        }
    }

    /** Undo the per-row PNG filters and convert each row to RGB. */
    private static RasterImage unfilter(byte[] raw, int width, int height, int colorType, int samples,
            byte[] palette) throws IOException {
        RasterImage image = new RasterImage(width, height);
        int stride = width * samples;
        byte[] prior = new byte[stride];
        byte[] line = new byte[stride];
        for (int y = 0; y < height; y++) {
            int offset = y * (stride + 1);
            int filter = raw[offset] & 0xFF;
            for (int index = 0; index < stride; index++) {
                int left = index >= samples ? line[index - samples] & 0xFF : 0;
                int up = prior[index] & 0xFF;
                int upLeft = index >= samples ? prior[index - samples] & 0xFF : 0;
                line[index] = (byte) ((raw[offset + 1 + index] & 0xFF) + predictor(filter, left, up, upLeft));
            }
            for (int x = 0; x < width; x++) writePixel(image, x, y, line, x * samples, colorType, palette);
            byte[] swap = prior;
            prior = line;
            line = swap;
        }
        return image;
    }

    private static int predictor(int filter, int left, int up, int upLeft) throws IOException {
        return switch (filter) {
            case 0 -> 0;
            case 1 -> left;
            case 2 -> up;
            case 3 -> (left + up) >> 1;
            case 4 -> paeth(left, up, upLeft);
            default -> throw new IOException("The PNG row filter is invalid.");
        };
    }

    private static int paeth(int left, int up, int upLeft) {
        int estimate = left + up - upLeft;
        int distanceLeft = Math.abs(estimate - left);
        int distanceUp = Math.abs(estimate - up);
        int distanceUpLeft = Math.abs(estimate - upLeft);
        if (distanceLeft <= distanceUp && distanceLeft <= distanceUpLeft) return left;
        return distanceUp <= distanceUpLeft ? up : upLeft;
    }

    private static void writePixel(RasterImage image, int x, int y, byte[] line, int at, int colorType,
            byte[] palette) throws IOException {
        switch (colorType) {
            case GRAY -> image.setRgb(x, y, line[at] & 0xFF, line[at] & 0xFF, line[at] & 0xFF);
            case GRAY_ALPHA -> {
                int shade = (line[at] & 0xFF) * (line[at + 1] & 0xFF) / 255;
                image.setRgb(x, y, shade, shade, shade);
            }
            case RGB -> image.setRgb(x, y, line[at] & 0xFF, line[at + 1] & 0xFF, line[at + 2] & 0xFF);
            case RGBA -> {
                int alpha = line[at + 3] & 0xFF;
                image.setRgb(x, y, (line[at] & 0xFF) * alpha / 255, (line[at + 1] & 0xFF) * alpha / 255,
                        (line[at + 2] & 0xFF) * alpha / 255);
            }
            default -> {
                int entry = (line[at] & 0xFF) * 3;
                if (entry + 2 >= palette.length) throw new IOException("The PNG palette is invalid.");
                image.setRgb(x, y, palette[entry] & 0xFF, palette[entry + 1] & 0xFF, palette[entry + 2] & 0xFF);
            }
        }
    }

    private static long unsignedInt(byte[] data, int at) {
        return (data[at] & 0xFFL) << 24 | (data[at + 1] & 0xFFL) << 16 | (data[at + 2] & 0xFFL) << 8
                | (data[at + 3] & 0xFFL);
    }
}
