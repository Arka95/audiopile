package com.audiopile.core.image;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
/** Decodes non-interlaced 8-bit PNGs (gray, gray+alpha, RGB, RGBA, palette); transparency is composited on black.
 * It collects the IHDR, PLTE and IDAT chunks, inflates the concatenated zlib stream, reverses the per-row
 * filters and converts each pixel to a packed RGB {@link RasterImage}. Chunk CRCs are not verified; anything
 * unsupported or damaged fails with an {@link IOException}.
 */
final class PngDecoder {
    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    // PNG color type codes from the IHDR chunk.
    private static final int GRAY = 0;
    private static final int RGB = 2;
    private static final int PALETTE = 3;
    private static final int GRAY_ALPHA = 4;
    private static final int RGBA = 6;

    private PngDecoder() {}

    /** True when the data starts with the 8-byte PNG signature; used to choose between the PNG and JPEG decoders. */
    static boolean matches(byte[] data) {
        if (data.length < SIGNATURE.length) return false;
        for (int index = 0; index < SIGNATURE.length; index++) {
            if (data[index] != SIGNATURE[index]) return false;
        }
        return true;
    }

    /** Walks the chunk list (each is a 4-byte big-endian length, 4-byte type, data, 4-byte CRC, so 12 bytes of
     * overhead): IHDR gives size and format (only 8-bit, deflate, standard filtering and no interlacing are accepted),
     * PLTE the palette, IDAT parts are joined into one zlib stream, IEND stops. Declared lengths are checked
     * against the data before use; the size limits are checked before the pixel buffer is sized.
     */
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
                // IHDR layout: width(4) height(4) bit depth(1) color type(1) compression(1) filter(1) interlace(1).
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

    /** Maps the IHDR color type to the number of 8-bit samples per pixel (gray and palette 1, gray+alpha 2,
     * RGB 3, RGBA 4); unknown types, including the initial -1 when no IHDR was seen, are rejected.
     */
    private static int samplesPerPixel(int colorType) throws IOException {
        return switch (colorType) {
            case GRAY, PALETTE -> 1;
            case GRAY_ALPHA -> 2;
            case RGB -> 3;
            case RGBA -> 4;
            default -> throw new IOException("This PNG encoding is not supported.");
        };
    }

    /** Inflates the zlib stream into exactly the expected size (one filter byte plus the row bytes, per row).
     * Allocating only the expected size, rather than trusting the stream, bounds memory; a short result is
     * truncation, and extra data is ignored. The {@link Inflater} is always released.
     */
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

    /** Undoes the per-row PNG filters and converts each row to RGB. Each row starts with a filter-type byte; every
     * byte is added (mod 256) to a predictor from the left, upper and upper-left bytes, where "left" is one pixel
     * ({@code samples} bytes) back. The previous row is kept in {@code prior} and the two buffers are swapped per row.
     */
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

    /** Returns the predictor for a PNG filter type: 0 None, 1 Sub (left), 2 Up, 3 Average of left and up (floored),
     * 4 Paeth; any other type is an invalid row.
     */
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

    /** The PNG Paeth predictor: estimates left + up - upLeft and returns whichever of the three neighbors is
     * closest to it, preferring left, then up, on ties (the order the specification requires).
     */
    private static int paeth(int left, int up, int upLeft) {
        int estimate = left + up - upLeft;
        int distanceLeft = Math.abs(estimate - left);
        int distanceUp = Math.abs(estimate - up);
        int distanceUpLeft = Math.abs(estimate - upLeft);
        if (distanceLeft <= distanceUp && distanceLeft <= distanceUpLeft) return left;
        return distanceUp <= distanceUpLeft ? up : upLeft;
    }

    /** Converts one unfiltered pixel starting at {@code at} to RGB: gray replicates the shade, alpha variants
     * are premultiplied against black ({@code channel * alpha / 255}), and palette indexes look up three bytes
     * per entry, failing if the index lies beyond the PLTE data.
     */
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

    /** Reads a big-endian 32-bit unsigned value as a {@code long} (PNG lengths and sizes use this byte order). */
    private static long unsignedInt(byte[] data, int at) {
        return (data[at] & 0xFFL) << 24 | (data[at + 1] & 0xFFL) << 16 | (data[at + 2] & 0xFFL) << 8
                | (data[at + 3] & 0xFFL);
    }
}
