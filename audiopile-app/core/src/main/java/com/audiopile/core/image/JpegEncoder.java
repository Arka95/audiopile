package com.audiopile.core.image;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
/** Encodes a picture as a baseline JPEG (YCbCr 4:4:4, standard Huffman tables). */
final class JpegEncoder {
    private static final int BLOCK = 8;
    private final RasterImage image;
    private final int[] luminanceQuantization;
    private final int[] chrominanceQuantization;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final BitWriter bits = new BitWriter(out);

    private JpegEncoder(RasterImage image, int quality) {
        this.image = image;
        this.luminanceQuantization = scaled(JpegTables.LUMINANCE_QUANTIZATION, quality);
        this.chrominanceQuantization = scaled(JpegTables.CHROMINANCE_QUANTIZATION, quality);
    }

    /** Encode with quality 1..100 using the usual libjpeg quantization scaling. */
    static byte[] encode(RasterImage image, int quality) throws IOException {
        if (quality < 1 || quality > 100) throw new IllegalArgumentException("JPEG quality must be 1..100.");
        return new JpegEncoder(image, quality).run();
    }

    private byte[] run() throws IOException {
        out.write(0xFF);
        out.write(0xD8);
        segment(0xE0, new byte[] {'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
        segment(0xDB, quantizationSegment());
        segment(0xC0, frameSegment());
        segment(0xC4, huffmanSegment());
        segment(0xDA, new byte[] {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0});
        encodeScan();
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private void encodeScan() throws IOException {
        double[][] planes = colorPlanes();
        HuffmanCodes luminanceDc = new HuffmanCodes(JpegTables.LUMINANCE_DC);
        HuffmanCodes luminanceAc = new HuffmanCodes(JpegTables.LUMINANCE_AC);
        HuffmanCodes chrominanceDc = new HuffmanCodes(JpegTables.CHROMINANCE_DC);
        HuffmanCodes chrominanceAc = new HuffmanCodes(JpegTables.CHROMINANCE_AC);
        int[] previousDc = new int[3];
        for (int top = 0; top < image.height(); top += BLOCK) {
            for (int left = 0; left < image.width(); left += BLOCK) {
                for (int component = 0; component < 3; component++) {
                    boolean luminance = component == 0;
                    int[] quantization = luminance ? luminanceQuantization : chrominanceQuantization;
                    int[] coefficients = quantized(block(planes[component], left, top), quantization);
                    previousDc[component] = encodeBlock(coefficients, previousDc[component],
                            luminance ? luminanceDc : chrominanceDc, luminance ? luminanceAc : chrominanceAc);
                }
            }
        }
        bits.flush();
    }

    private int encodeBlock(int[] coefficients, int previousDc, HuffmanCodes dc, HuffmanCodes ac) {
        int difference = coefficients[0] - previousDc;
        int size = magnitudeBits(difference);
        bits.write(dc.code(size), dc.length(size));
        writeAmplitude(difference, size);
        int zeros = 0;
        for (int k = 1; k < 64; k++) {
            int value = coefficients[JpegTables.ZIGZAG[k]];
            if (value == 0) { zeros++; continue; }
            for (; zeros >= 16; zeros -= 16) bits.write(ac.code(0xF0), ac.length(0xF0));
            int valueBits = magnitudeBits(value);
            int symbol = zeros << 4 | valueBits;
            bits.write(ac.code(symbol), ac.length(symbol));
            writeAmplitude(value, valueBits);
            zeros = 0;
        }
        if (zeros > 0) bits.write(ac.code(0x00), ac.length(0x00));
        return coefficients[0];
    }

    private void writeAmplitude(int value, int size) {
        if (size == 0) return;
        int amplitude = value < 0 ? value - 1 : value;
        bits.write(amplitude & ((1 << size) - 1), size);
    }

    private static int magnitudeBits(int value) {
        return 32 - Integer.numberOfLeadingZeros(Math.abs(value));
    }

    private static int[] quantized(double[] samples, int[] quantization) {
        double[] frequencies = DiscreteCosineTransform.forward(samples);
        int[] result = new int[64];
        for (int index = 0; index < 64; index++) result[index] = (int) Math.round(frequencies[index] / quantization[index]);
        return result;
    }

    /** Level-shifted 8x8 samples at the given corner; pixels past the edge repeat the last row or column. */
    private double[] block(double[] plane, int left, int top) {
        double[] samples = new double[64];
        for (int y = 0; y < BLOCK; y++) {
            for (int x = 0; x < BLOCK; x++) {
                int px = Math.min(left + x, image.width() - 1);
                int py = Math.min(top + y, image.height() - 1);
                samples[y * BLOCK + x] = plane[py * image.width() + px] - 128;
            }
        }
        return samples;
    }

    private double[][] colorPlanes() {
        int count = image.width() * image.height();
        double[][] planes = new double[3][count];
        for (int y = 0; y < image.height(); y++) {
            for (int x = 0; x < image.width(); x++) {
                int pixel = image.rgb(x, y);
                double red = pixel >> 16 & 0xFF;
                double green = pixel >> 8 & 0xFF;
                double blue = pixel & 0xFF;
                int index = y * image.width() + x;
                planes[0][index] = 0.299 * red + 0.587 * green + 0.114 * blue;
                planes[1][index] = -0.168736 * red - 0.331264 * green + 0.5 * blue + 128;
                planes[2][index] = 0.5 * red - 0.418688 * green - 0.081312 * blue + 128;
            }
        }
        return planes;
    }

    private static int[] scaled(int[] base, int quality) {
        int scale = quality < 50 ? 5000 / quality : 200 - quality * 2;
        int[] table = new int[64];
        for (int index = 0; index < 64; index++) {
            table[index] = Math.max(1, Math.min(255, (base[index] * scale + 50) / 100));
        }
        return table;
    }

    private byte[] quantizationSegment() {
        ByteArrayOutputStream segment = new ByteArrayOutputStream();
        int[][] tables = {luminanceQuantization, chrominanceQuantization};
        for (int id = 0; id < tables.length; id++) {
            segment.write(id);
            for (int k = 0; k < 64; k++) segment.write(tables[id][JpegTables.ZIGZAG[k]]);
        }
        return segment.toByteArray();
    }

    private byte[] frameSegment() {
        return new byte[] {8, (byte) (image.height() >> 8), (byte) image.height(),
            (byte) (image.width() >> 8), (byte) image.width(), 3, 1, 0x11, 0, 2, 0x11, 1, 3, 0x11, 1};
    }

    private static byte[] huffmanSegment() {
        ByteArrayOutputStream segment = new ByteArrayOutputStream();
        appendTable(segment, 0x00, JpegTables.LUMINANCE_DC);
        appendTable(segment, 0x10, JpegTables.LUMINANCE_AC);
        appendTable(segment, 0x01, JpegTables.CHROMINANCE_DC);
        appendTable(segment, 0x11, JpegTables.CHROMINANCE_AC);
        return segment.toByteArray();
    }

    private static void appendTable(ByteArrayOutputStream segment, int classAndId, JpegTables.HuffmanSpec spec) {
        segment.write(classAndId);
        for (int count : spec.counts()) segment.write(count);
        for (int symbol : spec.symbols()) segment.write(symbol);
    }

    private void segment(int marker, byte[] payload) {
        out.write(0xFF);
        out.write(marker);
        out.write((payload.length + 2) >> 8);
        out.write(payload.length + 2);
        out.writeBytes(payload);
    }

    /** Code word and length for each symbol of a Huffman table, assigned in canonical order. */
    private static final class HuffmanCodes {
        private final int[] codes = new int[256];
        private final int[] lengths = new int[256];

        HuffmanCodes(JpegTables.HuffmanSpec spec) {
            int code = 0;
            int next = 0;
            for (int length = 1; length <= 16; length++) {
                for (int index = 0; index < spec.counts()[length - 1]; index++) {
                    int symbol = spec.symbols()[next++];
                    codes[symbol] = code++;
                    lengths[symbol] = length;
                }
                code <<= 1;
            }
        }

        int code(int symbol) { return codes[symbol]; }

        int length(int symbol) {
            if (lengths[symbol] == 0) throw new IllegalStateException("Symbol has no Huffman code.");
            return lengths[symbol];
        }
    }

    /** Packs variable-length codes into bytes, inserting the zero byte JPEG requires after each 0xFF. */
    private static final class BitWriter {
        private final ByteArrayOutputStream target;
        private int buffer;
        private int count;

        BitWriter(ByteArrayOutputStream target) { this.target = target; }

        void write(int value, int length) {
            for (int shift = length - 1; shift >= 0; shift--) {
                buffer = buffer << 1 | (value >> shift & 1);
                if (++count == 8) emit();
            }
        }

        void flush() {
            while (count != 0) write(1, 1);
        }

        private void emit() {
            target.write(buffer);
            if (buffer == 0xFF) target.write(0);
            buffer = 0;
            count = 0;
        }
    }
}
