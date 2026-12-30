package com.audiopile.core.image;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
/** Encodes a {@link RasterImage} as a baseline JPEG (YCbCr 4:4:4, standard Annex K Huffman tables, one interleaved
 * scan, no restart markers). It converts RGB to YCbCr, runs the forward DCT and quantization per 8x8 block,
 * Huffman-codes the coefficients and wraps them in JFIF marker segments; instances are single-use.
 */
final class JpegEncoder {
    private static final int BLOCK = 8;
    private final RasterImage image;
    private final int[] luminanceQuantization;
    private final int[] chrominanceQuantization;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final BitWriter bits = new BitWriter(out);

    /** Captures the picture and precomputes both quantization tables for the requested quality. */
    private JpegEncoder(RasterImage image, int quality) {
        this.image = image;
        this.luminanceQuantization = scaled(JpegTables.LUMINANCE_QUANTIZATION, quality);
        this.chrominanceQuantization = scaled(JpegTables.CHROMINANCE_QUANTIZATION, quality);
    }

    /** Encodes with quality 1..100 using the usual libjpeg quantization scaling; other values throw
     * {@link IllegalArgumentException} because they indicate a programming error rather than bad input data.
     */
    static byte[] encode(RasterImage image, int quality) throws IOException {
        if (quality < 1 || quality > 100) throw new IllegalArgumentException("JPEG quality must be 1..100.");
        return new JpegEncoder(image, quality).run();
    }

    /** Writes the file in the mandatory order: SOI, JFIF APP0, DQT, SOF0, DHT, SOS header, entropy-coded scan, EOI. */
    private byte[] run() throws IOException {
        out.write(0xFF);
        out.write(0xD8);
        // JFIF 1.01, aspect-ratio units (0) with 1:1 density, no thumbnail.
        segment(0xE0, new byte[] {'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
        segment(0xDB, quantizationSegment());
        segment(0xC0, frameSegment());
        segment(0xC4, huffmanSegment());
        // SOS: 3 components (id, DC table nibble | AC table nibble): Y uses tables 0, Cb and Cr use tables 1;
        // then spectral range 0..63 and no successive approximation, as required for baseline.
        segment(0xDA, new byte[] {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0});
        encodeScan();
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    /** Emits all 8x8 blocks in raster order; with no subsampling each MCU is one Y, one Cb and one Cr block, in
     * that order. DC values are coded as differences from the previous block of the same component, so the
     * predictors persist across blocks. The final partial byte is flushed with padding bits.
     */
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

    /** Entropy-codes one quantized block (natural order) and returns its DC value as the next predictor.
     * DC: Huffman code of the size category of the difference, then the difference bits. AC, in zigzag order:
     * runs of zeros are counted and each non-zero value is coded as {@code (run << 4) | size} plus its bits;
     * runs of 16 or more first emit ZRL (0xF0) per 16 zeros, and trailing zeros end the block with EOB (0x00).
     */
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

    /** Writes the {@code size} low bits of the value's JPEG amplitude code: positives as-is, negatives as
     * value - 1 (one's complement of the magnitude), the inverse of the decoder's EXTEND step.
     */
    private void writeAmplitude(int value, int size) {
        if (size == 0) return;
        int amplitude = value < 0 ? value - 1 : value;
        bits.write(amplitude & ((1 << size) - 1), size);
    }

    /** Size category of a coefficient: the number of bits in its magnitude (0 for zero, 1 for +-1, 2 for 2..3, ...). */
    private static int magnitudeBits(int value) {
        return 32 - Integer.numberOfLeadingZeros(Math.abs(value));
    }

    /** Applies the forward DCT and divides each coefficient by its quantization step, rounding to the nearest
     * integer; both arrays are row-major, so the result stays in natural (not zigzag) order.
     */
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

    /** Converts every pixel to full-range JFIF YCbCr (Y, Cb, Cr planes of the image size, values 0..255), using the
     * BT.601 coefficients with Cb/Cr offset by 128 so they are centered like unsigned samples.
     */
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

    /** Scales a quality-50 base table like libjpeg: factor 5000/quality below 50, 200-2*quality from 50 up (a
     * percentage), rounded and clamped to 1..255 so each step fits a byte and is never zero.
     */
    private static int[] scaled(int[] base, int quality) {
        int scale = quality < 50 ? 5000 / quality : 200 - quality * 2;
        int[] table = new int[64];
        for (int index = 0; index < 64; index++) {
            table[index] = Math.max(1, Math.min(255, (base[index] * scale + 50) / 100));
        }
        return table;
    }

    /** Builds the DQT payload: two 8-bit tables (id 0 luminance, id 1 chrominance), each an id byte (precision
     * nibble 0) followed by 64 steps in zigzag order as the format requires.
     */
    private byte[] quantizationSegment() {
        ByteArrayOutputStream segment = new ByteArrayOutputStream();
        int[][] tables = {luminanceQuantization, chrominanceQuantization};
        for (int id = 0; id < tables.length; id++) {
            segment.write(id);
            for (int k = 0; k < 64; k++) segment.write(tables[id][JpegTables.ZIGZAG[k]]);
        }
        return segment.toByteArray();
    }

    /** Builds the SOF0 payload: 8-bit precision, height and width as big-endian 16-bit values, then three components
     * (id, sampling factors 0x11 = 1x1 so no subsampling, quantization table id): Y uses table 0, Cb and Cr table 1.
     */
    private byte[] frameSegment() {
        return new byte[] {8, (byte) (image.height() >> 8), (byte) image.height(),
            (byte) (image.width() >> 8), (byte) image.width(), 3, 1, 0x11, 0, 2, 0x11, 1, 3, 0x11, 1};
    }

    /** Builds the DHT payload with the four standard tables; the id byte is class (0 = DC, 1 = AC) in the high nibble and table id in the low nibble. */
    private static byte[] huffmanSegment() {
        ByteArrayOutputStream segment = new ByteArrayOutputStream();
        appendTable(segment, 0x00, JpegTables.LUMINANCE_DC);
        appendTable(segment, 0x10, JpegTables.LUMINANCE_AC);
        appendTable(segment, 0x01, JpegTables.CHROMINANCE_DC);
        appendTable(segment, 0x11, JpegTables.CHROMINANCE_AC);
        return segment.toByteArray();
    }

    /** Appends one DHT table entry: the class/id byte, the 16 per-length code counts, then the symbols in code order. */
    private static void appendTable(ByteArrayOutputStream segment, int classAndId, JpegTables.HuffmanSpec spec) {
        segment.write(classAndId);
        for (int count : spec.counts()) segment.write(count);
        for (int symbol : spec.symbols()) segment.write(symbol);
    }

    /** Writes a marker segment: 0xFF, the marker code, then a 16-bit big-endian length that counts itself (payload + 2), then the payload. */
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

        /** Assigns canonical codes: within a length codes count up from the previous one, and moving to the next
         * length shifts left by one bit; symbols are taken in the spec's order, so the result matches what a decoder derives from the DHT.
         */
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

        /** Returns the code length of a symbol; asking for a symbol the table does not define is a programming error. */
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

        /** Appends the low {@code length} bits of value most-significant first, emitting a byte each time 8 accumulate. */
        void write(int value, int length) {
            for (int shift = length - 1; shift >= 0; shift--) {
                buffer = buffer << 1 | (value >> shift & 1);
                if (++count == 8) emit();
            }
        }

        /** Pads the last partial byte with 1 bits, as the JPEG standard recommends for the end of entropy data. */
        void flush() {
            while (count != 0) write(1, 1);
        }

        /** Writes the completed byte; a data byte of 0xFF is followed by 0x00 (byte stuffing) so it is never read as a marker. */
        private void emit() {
            target.write(buffer);
            if (buffer == 0xFF) target.write(0);
            buffer = 0;
            count = 0;
        }
    }
}
