package com.audiopile.core.image;

import java.io.IOException;
import java.util.Arrays;
/** Decodes baseline and extended-sequential Huffman JPEGs: 8-bit grayscale or YCbCr/RGB, any subsampling,
 * restart intervals, single interleaved scan. Progressive, arithmetic-coded and CMYK files are rejected.
 */
final class JpegDecoder {
    private static final int EOI = 0xD9;
    private static final int SOS = 0xDA;
    private static final int DQT = 0xDB;
    private static final int DHT = 0xC4;
    private static final int DRI = 0xDD;
    private static final int SOF_BASELINE = 0xC0;
    private static final int SOF_EXTENDED = 0xC1;
    private static final int APP_ADOBE = 0xEE;
    private static final int BLOCK = 8;

    private final byte[] data;
    private int position;
    private final int[][] quantization = new int[4][];
    private final HuffmanTable[] dcTables = new HuffmanTable[4];
    private final HuffmanTable[] acTables = new HuffmanTable[4];
    private Frame frame;
    private int restartInterval;
    private boolean adobeRgb;
    private int bitBuffer;
    private int bitCount;

    private static final class Component {
        final int id;
        final int horizontal;
        final int vertical;
        final int quantizationId;
        int dcTable;
        int acTable;
        int stride;
        byte[] plane;

        Component(int id, int horizontal, int vertical, int quantizationId) {
            this.id = id;
            this.horizontal = horizontal;
            this.vertical = vertical;
            this.quantizationId = quantizationId;
        }
    }

    private record Frame(int width, int height, Component[] components, int maxHorizontal, int maxVertical,
            int mcusAcross, int mcusDown) {}

    private JpegDecoder(byte[] data) { this.data = data; }

    static RasterImage decode(byte[] data) throws IOException {
        return new JpegDecoder(data).run();
    }

    private RasterImage run() throws IOException {
        if (data.length < 4 || u8(0) != 0xFF || u8(1) != 0xD8) throw new IOException("The image is not a JPEG.");
        position = 2;
        while (true) {
            int marker = nextMarker();
            switch (marker) {
                case EOI -> throw new IOException("The JPEG has no image data.");
                case SOF_BASELINE, SOF_EXTENDED -> readFrame();
                case DQT -> readQuantization();
                case DHT -> readHuffman();
                case DRI -> readRestartInterval();
                case APP_ADOBE -> readAdobe();
                case SOS -> { return decodeScan(); }
                default -> {
                    if (marker >= 0xC0 && marker <= 0xCF && marker != DHT && marker != 0xC8 && marker != 0xCC) {
                        throw new IOException("This JPEG encoding is not supported.");
                    }
                    skipSegment();
                }
            }
        }
    }

    private void readFrame() throws IOException {
        int end = segmentEnd();
        int precision = u8(position);
        int height = u16(position + 1);
        int width = u16(position + 3);
        int count = u8(position + 5);
        if (precision != 8 || (count != 1 && count != 3)) throw new IOException("This JPEG encoding is not supported.");
        if (position + 6 + count * 3 > end) throw truncated();
        Component[] components = new Component[count];
        int maxHorizontal = 1;
        int maxVertical = 1;
        for (int index = 0; index < count; index++) {
            int at = position + 6 + index * 3;
            int horizontal = count == 1 ? 1 : u8(at + 1) >> 4;
            int vertical = count == 1 ? 1 : u8(at + 1) & 15;
            int quantizationId = u8(at + 2);
            if (horizontal < 1 || horizontal > 4 || vertical < 1 || vertical > 4 || quantizationId > 3) {
                throw new IOException("The JPEG frame is invalid.");
            }
            components[index] = new Component(u8(at), horizontal, vertical, quantizationId);
            maxHorizontal = Math.max(maxHorizontal, horizontal);
            maxVertical = Math.max(maxVertical, vertical);
        }
        RasterImage.requireValidSize(width, height);
        int mcusAcross = ceilDiv(width, BLOCK * maxHorizontal);
        int mcusDown = ceilDiv(height, BLOCK * maxVertical);
        for (Component component : components) {
            component.stride = mcusAcross * component.horizontal * BLOCK;
            component.plane = new byte[component.stride * mcusDown * component.vertical * BLOCK];
        }
        frame = new Frame(width, height, components, maxHorizontal, maxVertical, mcusAcross, mcusDown);
        position = end;
    }

    private void readQuantization() throws IOException {
        int end = segmentEnd();
        while (position < end) {
            int info = u8(position++);
            int id = info & 15;
            boolean wide = info >> 4 != 0;
            if (id > 3 || position + (wide ? 128 : 64) > end) throw new IOException("The JPEG quantization table is invalid.");
            int[] table = new int[64];
            for (int index = 0; index < 64; index++) {
                table[index] = wide ? u16(position) : u8(position);
                position += wide ? 2 : 1;
            }
            quantization[id] = table;
        }
        position = end;
    }

    private void readHuffman() throws IOException {
        int end = segmentEnd();
        while (position < end) {
            int info = u8(position++);
            int id = info & 15;
            if (id > 3 || position + 16 > end) throw new IOException("The JPEG Huffman table is invalid.");
            int[] counts = new int[16];
            int total = 0;
            for (int index = 0; index < 16; index++) total += counts[index] = u8(position++);
            if (total > 256 || position + total > end) throw new IOException("The JPEG Huffman table is invalid.");
            int[] symbols = new int[total];
            for (int index = 0; index < total; index++) symbols[index] = u8(position++);
            HuffmanTable table = new HuffmanTable(counts, symbols);
            if (info >> 4 == 0) dcTables[id] = table;
            else acTables[id] = table;
        }
        position = end;
    }

    private void readRestartInterval() throws IOException {
        int end = segmentEnd();
        restartInterval = u16(position);
        position = end;
    }

    private void readAdobe() throws IOException {
        int end = segmentEnd();
        if (end - position >= 12 && u8(position) == 'A' && u8(position + 1) == 'd' && u8(position + 2) == 'o') {
            adobeRgb = u8(position + 11) == 0;
        }
        position = end;
    }

    private RasterImage decodeScan() throws IOException {
        if (frame == null) throw new IOException("The JPEG scan has no frame.");
        int end = segmentEnd();
        int count = u8(position);
        if (count != frame.components().length || position + 1 + count * 2 > end) {
            throw new IOException("This JPEG encoding is not supported.");
        }
        for (int index = 0; index < count; index++) {
            Component component = component(u8(position + 1 + index * 2));
            int tables = u8(position + 2 + index * 2);
            component.dcTable = tables >> 4;
            component.acTable = tables & 15;
            if (component.dcTable > 3 || component.acTable > 3 || quantization[component.quantizationId] == null
                    || dcTables[component.dcTable] == null || acTables[component.acTable] == null) {
                throw new IOException("The JPEG scan refers to a missing table.");
            }
        }
        position = end;
        decodeBlocks();
        return toRaster();
    }

    private Component component(int id) throws IOException {
        for (Component component : frame.components()) {
            if (component.id == id) return component;
        }
        throw new IOException("The JPEG scan refers to an unknown component.");
    }

    private void decodeBlocks() throws IOException {
        int[] previousDc = new int[frame.components().length];
        int total = frame.mcusAcross() * frame.mcusDown();
        for (int mcu = 0; mcu < total; mcu++) {
            if (restartInterval > 0 && mcu > 0 && mcu % restartInterval == 0) {
                skipToRestart();
                Arrays.fill(previousDc, 0);
            }
            int mcuX = mcu % frame.mcusAcross();
            int mcuY = mcu / frame.mcusAcross();
            for (int index = 0; index < frame.components().length; index++) {
                Component component = frame.components()[index];
                for (int blockY = 0; blockY < component.vertical; blockY++) {
                    for (int blockX = 0; blockX < component.horizontal; blockX++) {
                        double[] coefficients = new double[64];
                        previousDc[index] = readBlock(component, previousDc[index], coefficients);
                        store(component, DiscreteCosineTransform.inverse(coefficients),
                                (mcuX * component.horizontal + blockX) * BLOCK,
                                (mcuY * component.vertical + blockY) * BLOCK);
                    }
                }
            }
        }
    }

    /** Read one block's coefficients, dequantized and placed in natural order; returns the new DC predictor. */
    private int readBlock(Component component, int previousDc, double[] coefficients) throws IOException {
        int[] table = quantization[component.quantizationId];
        int size = decodeSymbol(dcTables[component.dcTable]);
        if (size > 16) throw new IOException("The JPEG data is invalid.");
        int dc = previousDc + (size == 0 ? 0 : extend(readBits(size), size));
        coefficients[0] = dc * table[0];
        HuffmanTable ac = acTables[component.acTable];
        for (int k = 1; k < 64; ) {
            int symbol = decodeSymbol(ac);
            int run = symbol >> 4;
            int bits = symbol & 15;
            if (bits == 0) {
                if (run != 15) break;
                k += 16;
                continue;
            }
            k += run;
            if (k > 63) throw new IOException("The JPEG data is invalid.");
            coefficients[JpegTables.ZIGZAG[k]] = extend(readBits(bits), bits) * table[k];
            k++;
        }
        return dc;
    }

    private void store(Component component, double[] samples, int left, int top) {
        for (int y = 0; y < BLOCK; y++) {
            for (int x = 0; x < BLOCK; x++) {
                int value = (int) Math.round(samples[y * BLOCK + x]) + 128;
                component.plane[(top + y) * component.stride + left + x] = (byte) Math.max(0, Math.min(255, value));
            }
        }
    }

    private RasterImage toRaster() throws IOException {
        RasterImage image = new RasterImage(frame.width(), frame.height());
        Component[] components = frame.components();
        for (int y = 0; y < frame.height(); y++) {
            for (int x = 0; x < frame.width(); x++) {
                int first = sample(components[0], x, y);
                if (components.length == 1) {
                    image.setRgb(x, y, first, first, first);
                } else if (adobeRgb) {
                    image.setRgb(x, y, first, sample(components[1], x, y), sample(components[2], x, y));
                } else {
                    int blue = sample(components[1], x, y) - 128;
                    int red = sample(components[2], x, y) - 128;
                    image.setRgb(x, y, clamp(first + 1.402 * red),
                            clamp(first - 0.344136 * blue - 0.714136 * red), clamp(first + 1.772 * blue));
                }
            }
        }
        return image;
    }

    private int sample(Component component, int x, int y) {
        int px = x * component.horizontal / frame.maxHorizontal();
        int py = y * component.vertical / frame.maxVertical();
        return component.plane[py * component.stride + px] & 0xFF;
    }

    private static int clamp(double value) { return (int) Math.max(0, Math.min(255, Math.round(value))); }

    private static int extend(int value, int bits) {
        return value < 1 << (bits - 1) ? value - (1 << bits) + 1 : value;
    }

    private static int ceilDiv(int value, int divisor) { return (value + divisor - 1) / divisor; }

    private int decodeSymbol(HuffmanTable table) throws IOException {
        int code = 0;
        for (int length = 1; length <= 16; length++) {
            code = code << 1 | readBit();
            if (table.maxCode[length] >= 0 && code <= table.maxCode[length]) {
                int index = table.firstIndex[length] + code - table.minCode[length];
                if (index < 0 || index >= table.symbols.length) break;
                return table.symbols[index];
            }
        }
        throw new IOException("The JPEG data is invalid.");
    }

    private int readBits(int count) throws IOException {
        int value = 0;
        for (int index = 0; index < count; index++) value = value << 1 | readBit();
        return value;
    }

    private int readBit() throws IOException {
        if (bitCount == 0) {
            bitBuffer = nextEntropyByte();
            bitCount = 8;
        }
        bitCount--;
        return bitBuffer >> bitCount & 1;
    }

    private int nextEntropyByte() throws IOException {
        if (position >= data.length) throw truncated();
        int value = u8(position++);
        if (value == 0xFF) {
            if (position >= data.length) throw truncated();
            if (u8(position) != 0) throw new IOException("The JPEG data ended early.");
            position++;
        }
        return value;
    }

    private void skipToRestart() throws IOException {
        bitCount = 0;
        for (; position + 1 < data.length; position++) {
            if (u8(position) == 0xFF && u8(position + 1) >= 0xD0 && u8(position + 1) <= 0xD7) {
                position += 2;
                return;
            }
        }
        throw truncated();
    }

    private int nextMarker() throws IOException {
        while (position < data.length && u8(position) != 0xFF) position++;
        while (position < data.length && u8(position) == 0xFF) position++;
        if (position >= data.length) throw truncated();
        return u8(position++);
    }

    /** Position just past the current segment; leaves {@code position} at the segment payload. */
    private int segmentEnd() throws IOException {
        if (position + 2 > data.length) throw truncated();
        int length = u16(position);
        if (length < 2 || position + length > data.length) throw truncated();
        int end = position + length;
        position += 2;
        return end;
    }

    private void skipSegment() throws IOException { position = segmentEnd(); }

    private int u8(int at) throws IOException {
        if (at < 0 || at >= data.length) throw truncated();
        return data[at] & 0xFF;
    }

    private int u16(int at) throws IOException { return u8(at) << 8 | u8(at + 1); }

    private static IOException truncated() { return new IOException("The JPEG data is truncated."); }

    /** Canonical Huffman decoding tables built from per-length code counts (T.81 section F.2.2.3). */
    private static final class HuffmanTable {
        final int[] maxCode = new int[17];
        final int[] minCode = new int[17];
        final int[] firstIndex = new int[17];
        final int[] symbols;

        HuffmanTable(int[] counts, int[] symbols) {
            this.symbols = symbols;
            int code = 0;
            int index = 0;
            for (int length = 1; length <= 16; length++) {
                firstIndex[length] = index;
                minCode[length] = code;
                code += counts[length - 1];
                index += counts[length - 1];
                maxCode[length] = counts[length - 1] == 0 ? -1 : code - 1;
                code <<= 1;
            }
        }
    }
}
