package com.audiopile.core.image;

import java.io.IOException;
import java.util.Arrays;
/** Decodes baseline, extended-sequential and progressive Huffman JPEGs: 8-bit grayscale or YCbCr/RGB, any subsampling,
 * restart intervals. Arithmetic-coded, lossless and CMYK files are rejected, as are sequential files split into several scans.
 * It walks the marker segments, collects the frame, quantization and Huffman tables, then entropy-decodes the
 * image data block by block (Huffman, dequantize, inverse DCT) into per-component planes and converts them to RGB.
 * A progressive file sends each block in pieces over several scans, so its coefficients are collected until the end of the file.
 * Every malformed or truncated input fails with an {@link IOException}; instances are single-use.
 */
final class JpegDecoder {
    // Marker codes: the byte that follows 0xFF in a marker.
    private static final int EOI = 0xD9;
    private static final int SOS = 0xDA;
    private static final int DQT = 0xDB;
    private static final int DHT = 0xC4;
    private static final int DRI = 0xDD;
    private static final int SOF_BASELINE = 0xC0;
    private static final int SOF_EXTENDED = 0xC1;
    private static final int SOF_PROGRESSIVE = 0xC2;
    private static final int APP_ADOBE = 0xEE;
    private static final int BLOCK = 8;
    // Encoders use about ten scans; the limit stops a small hostile file from repeating full-image passes.
    private static final int MAX_SCANS = 100;

    private final byte[] data;
    private int position;
    // Up to four tables per kind, indexed by the id declared in the stream.
    private final int[][] quantization = new int[4][];
    private final HuffmanTable[] dcTables = new HuffmanTable[4];
    private final HuffmanTable[] acTables = new HuffmanTable[4];
    private Frame frame;
    private int restartInterval;
    private boolean adobeRgb;
    private boolean progressive;
    private int scans;
    // Progressive scans only: how many further blocks have no new coefficients in the current band.
    private int emptyBlocks;
    // Entropy bit reader state: current byte and how many of its bits are still unread.
    private int bitBuffer;
    private int bitCount;

    /** One color channel: its sampling factors, table selectors and the decoded sample plane (padded to whole MCUs). */
    private static final class Component {
        final int id;
        final int horizontal;
        final int vertical;
        final int quantizationId;
        int dcTable;
        int acTable;
        int stride;
        byte[] plane;
        // Progressive files only: 64 values per block in natural order, and the table in force at the first scan.
        short[] coefficients;
        int[] table;

        Component(int id, int horizontal, int vertical, int quantizationId) {
            this.id = id;
            this.horizontal = horizontal;
            this.vertical = vertical;
            this.quantizationId = quantizationId;
        }
    }

    /** Validated frame header: image size, components, the largest sampling factors and the MCU grid dimensions. */
    private record Frame(int width, int height, Component[] components, int maxHorizontal, int maxVertical,
            int mcusAcross, int mcusDown) {}

    /** The slice of each block a progressive scan carries: zigzag range, bit position, and whether it refines earlier values. */
    private record Band(int first, int last, int shift, boolean refines) {}

    private JpegDecoder(byte[] data) { this.data = data; }

    /** Decodes a complete JPEG file with a fresh single-use decoder; throws {@link IOException} if it is invalid or unsupported. */
    static RasterImage decode(byte[] data) throws IOException {
        return new JpegDecoder(data).run();
    }

    /** Checks the SOI signature (FF D8), then dispatches marker segments in file order and returns the picture
     * after the only scan of a sequential file or at the end marker of a progressive one. Other SOFn markers
     * (lossless, arithmetic) are rejected; all other unknown segments (APPn, COM, ...) are skipped by their length.
     */
    private RasterImage run() throws IOException {
        if (data.length < 4 || u8(0) != 0xFF || u8(1) != 0xD8) throw new IOException("The image is not a JPEG.");
        position = 2;
        while (true) {
            int marker = nextMarker();
            switch (marker) {
                case EOI -> {
                    if (scans == 0) throw new IOException("The JPEG has no image data.");
                    return finishProgressive();
                }
                case SOF_BASELINE, SOF_EXTENDED, SOF_PROGRESSIVE -> {
                    if (frame != null) throw new IOException("The JPEG frame is invalid.");
                    progressive = marker == SOF_PROGRESSIVE;
                    readFrame();
                }
                case DQT -> readQuantization();
                case DHT -> readHuffman();
                case DRI -> readRestartInterval();
                case APP_ADOBE -> readAdobe();
                case SOS -> {
                    if (!progressive) return decodeScan();
                    decodeProgressiveScan();
                }
                default -> {
                    // C0-CF are frame markers except C4 (DHT), C8 (reserved) and CC (arithmetic conditioning).
                    if (marker >= 0xC0 && marker <= 0xCF && marker != DHT && marker != 0xC8 && marker != 0xCC) {
                        throw new IOException("This JPEG encoding is not supported.");
                    }
                    skipSegment();
                }
            }
        }
    }

    /** Parses a SOF payload: precision (must be 8), height, width, then per component id, sampling factors
     * (high nibble horizontal, low vertical) and quantization table id. Allocates one plane per component (or, for a
     * progressive file, its coefficients) sized to whole MCUs, after the dimensions pass the {@link RasterImage} size limits, so a hostile header cannot force a huge allocation.
     */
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
            int samples = component.stride * mcusDown * component.vertical * BLOCK;
            if (progressive) component.coefficients = new short[samples];
            else component.plane = new byte[samples];
        }
        frame = new Frame(width, height, components, maxHorizontal, maxVertical, mcusAcross, mcusDown);
        position = end;
    }

    /** Parses a DQT segment, which may hold several tables: each starts with a byte whose high nibble is the
     * precision (0 = 8-bit, otherwise 16-bit) and low nibble the table id, followed by 64 values in zigzag order.
     * Values are stored in that zigzag order, matching the index {@code k} used when dequantizing.
     */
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

    /** Parses a DHT segment, possibly several tables: a class/id byte (high nibble 0 = DC, else AC), 16 counts of
     * codes per length, then that many symbols. The total is capped at 256 and checked against the segment end
     * before any symbol is read.
     */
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

    /** Reads the DRI value: the number of MCUs between restart markers (0 disables restarts). */
    private void readRestartInterval() throws IOException {
        int end = segmentEnd();
        restartInterval = u16(position);
        position = end;
    }

    /** Inspects an APP14 "Adobe" segment: the transform byte at payload offset 11 (after the 5-byte tag, version
     * and two flag words) is 0 when the three components are stored as plain RGB rather than YCbCr. Other APP14 data is ignored.
     */
    private void readAdobe() throws IOException {
        int end = segmentEnd();
        if (end - position >= 12 && u8(position) == 'A' && u8(position + 1) == 'd' && u8(position + 2) == 'o') {
            adobeRgb = u8(position + 11) == 0;
        }
        position = end;
    }

    /** Parses the SOS header (component count, then per component its id and DC/AC table nibbles), verifies the scan
     * covers all frame components and that every referenced table was defined, then decodes the entropy data
     * that follows and converts it to RGB. A sequential file must hold everything in this one scan.
     */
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

    /** Parses a progressive SOS header and adds the scan's values to the coefficients of the components it names.
     * A scan carries either DC values (any components) or one AC range of a single component, and only the
     * Huffman tables it uses have to exist.
     */
    private void decodeProgressiveScan() throws IOException {
        if (frame == null) throw new IOException("The JPEG scan has no frame.");
        if (++scans > MAX_SCANS) throw new IOException("The JPEG has too many scans.");
        int end = segmentEnd();
        int count = u8(position);
        if (count < 1 || count > frame.components().length || position + 4 + count * 2 > end) {
            throw new IOException("The JPEG scan is invalid.");
        }
        int at = position + 1 + count * 2;
        Band band = new Band(u8(at), u8(at + 1), u8(at + 2) & 15, u8(at + 2) >> 4 != 0);
        boolean dc = band.first() == 0;
        if (band.last() > 63 || band.shift() > 13 || (dc ? band.last() != 0 : count != 1 || band.last() < band.first())) {
            throw new IOException("The JPEG scan is invalid.");
        }
        Component[] scanned = new Component[count];
        for (int index = 0; index < count; index++) {
            Component component = component(u8(position + 1 + index * 2));
            int tables = u8(position + 2 + index * 2);
            component.dcTable = tables >> 4;
            component.acTable = tables & 15;
            if (component.table == null) component.table = quantization[component.quantizationId];
            if (component.dcTable > 3 || component.acTable > 3 || component.table == null
                    || (dc && !band.refines() && dcTables[component.dcTable] == null)
                    || (!dc && acTables[component.acTable] == null)) {
                throw new IOException("The JPEG scan refers to a missing table.");
            }
            scanned[index] = component;
        }
        position = end;
        decodeProgressiveBlocks(scanned, band);
    }

    /** Visits the scan's blocks in file order: whole MCUs when several components are interleaved, otherwise only
     * the blocks that cover the component's own pixels, which can be fewer than the padded MCU grid holds.
     */
    private void decodeProgressiveBlocks(Component[] scanned, Band band) throws IOException {
        boolean interleaved = scanned.length > 1;
        Component only = scanned[0];
        int across = interleaved ? frame.mcusAcross()
                : ceilDiv(ceilDiv(frame.width() * only.horizontal, frame.maxHorizontal()), BLOCK);
        int down = interleaved ? frame.mcusDown()
                : ceilDiv(ceilDiv(frame.height() * only.vertical, frame.maxVertical()), BLOCK);
        int[] previousDc = new int[scanned.length];
        bitCount = 0;
        emptyBlocks = 0;
        for (int unit = 0; unit < across * down; unit++) {
            if (restartInterval > 0 && unit > 0 && unit % restartInterval == 0) {
                skipToRestart();
                Arrays.fill(previousDc, 0);
                emptyBlocks = 0;
            }
            for (int index = 0; index < scanned.length; index++) {
                Component component = scanned[index];
                int horizontal = interleaved ? component.horizontal : 1;
                int vertical = interleaved ? component.vertical : 1;
                for (int block = 0; block < horizontal * vertical; block++) {
                    int column = unit % across * horizontal + block % horizontal;
                    int row = unit / across * vertical + block / horizontal;
                    int offset = (row * (component.stride / BLOCK) + column) * 64;
                    if (band.first() == 0) previousDc[index] = readDc(component, offset, band, previousDc[index]);
                    else if (band.refines()) refineAc(component, offset, band);
                    else readAc(component, offset, band);
                }
            }
        }
        bitCount = 0;
    }

    /** Reads a block's DC value and returns the new predictor; a refining scan only adds one lower bit to it. */
    private int readDc(Component component, int offset, Band band, int previousDc) throws IOException {
        if (band.refines()) {
            if (readBit() != 0) component.coefficients[offset] |= (short) (1 << band.shift());
            return previousDc;
        }
        int size = decodeSymbol(dcTables[component.dcTable]);
        if (size > 16) throw new IOException("The JPEG data is invalid.");
        int dc = previousDc + (size == 0 ? 0 : extend(readBits(size), size));
        component.coefficients[offset] = (short) (dc << band.shift());
        return dc;
    }

    /** Reads the first bits of a block's AC range. Symbols work as in {@link #readBlock}, except that size 0 with a
     * run below 15 ends the range for this block and for a counted number of following blocks.
     */
    private void readAc(Component component, int offset, Band band) throws IOException {
        if (emptyBlocks > 0) {
            emptyBlocks--;
            return;
        }
        for (int k = band.first(); k <= band.last(); ) {
            int symbol = decodeSymbol(acTables[component.acTable]);
            int run = symbol >> 4;
            int bits = symbol & 15;
            if (bits == 0) {
                if (run != 15) {
                    emptyBlocks = (1 << run) + readBits(run) - 1;
                    return;
                }
                k += 16;
                continue;
            }
            k += run;
            if (k > band.last()) throw new IOException("The JPEG data is invalid.");
            component.coefficients[offset + JpegTables.ZIGZAG[k]] = (short) (extend(readBits(bits), bits) << band.shift());
            k++;
        }
    }

    /** Adds one lower bit to a block's AC range: each symbol places at most one new value of +1 or -1 at this bit
     * position after skipping {@code run} zeros, and every nonzero value passed on the way takes a correction bit.
     */
    private void refineAc(Component component, int offset, Band band) throws IOException {
        int k = band.first();
        if (emptyBlocks == 0) {
            for (; k <= band.last(); k++) {
                int symbol = decodeSymbol(acTables[component.acTable]);
                int run = symbol >> 4;
                int bits = symbol & 15;
                if (bits > 1) throw new IOException("The JPEG data is invalid.");
                if (bits == 0 && run != 15) {
                    emptyBlocks = (1 << run) + readBits(run);
                    break;
                }
                int added = bits == 0 ? 0 : (readBit() != 0 ? 1 : -1) * (1 << band.shift());
                k = correctNonzero(component, offset, band, k, run);
                if (added == 0) continue;
                if (k > band.last()) throw new IOException("The JPEG data is invalid.");
                component.coefficients[offset + JpegTables.ZIGZAG[k]] = (short) added;
            }
        }
        if (emptyBlocks > 0) {
            correctNonzero(component, offset, band, k, Integer.MAX_VALUE);
            emptyBlocks--;
        }
    }

    /** Moves from {@code k} past {@code zeros} zero values, reading a correction bit for each nonzero value on the way;
     * returns the position of the next zero value, or one past the range when it ends first.
     */
    private int correctNonzero(Component component, int offset, Band band, int k, int zeros) throws IOException {
        for (; k <= band.last(); k++) {
            int at = offset + JpegTables.ZIGZAG[k];
            int value = component.coefficients[at];
            if (value == 0) {
                if (zeros-- == 0) break;
            } else if (readBit() != 0) {
                component.coefficients[at] = (short) (value + (value > 0 ? 1 : -1) * (1 << band.shift()));
            }
        }
        return k;
    }

    /** Turns the collected coefficients into sample planes and then RGB. Each component's coefficients are released
     * before the next plane is allocated, which keeps peak memory close to that of a sequential file.
     */
    private RasterImage finishProgressive() throws IOException {
        for (Component component : frame.components()) {
            if (component.table == null) throw new IOException("The JPEG is missing a color channel.");
            short[] values = component.coefficients;
            component.plane = new byte[values.length];
            int blocksAcross = component.stride / BLOCK;
            for (int block = 0; block < values.length / 64; block++) {
                double[] coefficients = new double[64];
                for (int k = 0; k < 64; k++) {
                    int at = JpegTables.ZIGZAG[k];
                    coefficients[at] = values[block * 64 + at] * component.table[k];
                }
                store(component, DiscreteCosineTransform.inverse(coefficients),
                        block % blocksAcross * BLOCK, block / blocksAcross * BLOCK);
            }
            component.coefficients = null;
        }
        return toRaster();
    }

    /** Finds the frame component with the given id; an id the scan names but the frame never declared is an error. */
    private Component component(int id) throws IOException {
        for (Component component : frame.components()) {
            if (component.id == id) return component;
        }
        throw new IOException("The JPEG scan refers to an unknown component.");
    }

    /** Walks the MCUs in raster order; inside each MCU the components are interleaved, each contributing
     * {@code horizontal x vertical} 8x8 blocks. At every restart interval it resynchronizes to the RSTn marker
     * and resets the DC predictors; each decoded block is inverse-DCT'd and written into its component plane.
     */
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

    /** Reads one block's coefficients, dequantized and placed in natural order; returns the new DC predictor.
     * DC is a Huffman-coded size category plus that many difference bits added to the previous DC. AC symbols
     * are {@code run << 4 | size}: 0x00 ends the block, 0xF0 skips 16 zeros, otherwise skip {@code run}
     * zigzag positions and read one value. Overruns past index 63 are rejected.
     */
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

    /** Writes an 8x8 block of inverse-DCT output into the component plane at (left, top): adds the +128 level shift
     * that the encoder removed, rounds, and clamps to 0..255 because quantization error can overshoot.
     */
    private void store(Component component, double[] samples, int left, int top) {
        for (int y = 0; y < BLOCK; y++) {
            for (int x = 0; x < BLOCK; x++) {
                int value = (int) Math.round(samples[y * BLOCK + x]) + 128;
                component.plane[(top + y) * component.stride + left + x] = (byte) Math.max(0, Math.min(255, value));
            }
        }
    }

    /** Builds the RGB picture from the component planes: one component is gray, three components flagged Adobe-RGB
     * are copied as-is, otherwise they are YCbCr converted with the JFIF full-range equations (Cb/Cr centered on 128).
     */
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

    /** Returns the component's sample covering image pixel (x, y); subsampled planes are upsampled by nearest neighbour
     * (integer scaling by the component's factor relative to the maximum factor).
     */
    private int sample(Component component, int x, int y) {
        int px = x * component.horizontal / frame.maxHorizontal();
        int py = y * component.vertical / frame.maxVertical();
        return component.plane[py * component.stride + px] & 0xFF;
    }

    /** Rounds a color value to the nearest integer limited to the 0..255 byte range. */
    private static int clamp(double value) { return (int) Math.max(0, Math.min(255, Math.round(value))); }

    /** T.81 EXTEND: turns a {@code bits}-wide raw value into a signed number; values whose top bit is 0
     * are negative (value - 2^bits + 1), so e.g. 3 bits 000..011 map to -7..-4 and 100..111 stay 4..7.
     */
    private static int extend(int value, int bits) {
        return value < 1 << (bits - 1) ? value - (1 << bits) + 1 : value;
    }

    /** Integer division rounding up, used to count the MCUs needed to cover a partial edge block. */
    private static int ceilDiv(int value, int divisor) { return (value + divisor - 1) / divisor; }

    /** Canonical Huffman decode: appends bits one at a time, and at each length checks whether the code falls in that
     * length's range (maxCode); the symbol index is the length's first index plus the offset from its minCode.
     * Codes longer than 16 bits or pointing outside the symbol list are invalid data.
     */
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

    /** Reads {@code count} bits most-significant first into an unsigned value. */
    private int readBits(int count) throws IOException {
        int value = 0;
        for (int index = 0; index < count; index++) value = value << 1 | readBit();
        return value;
    }

    /** Returns the next bit (MSB first), refilling the 8-bit buffer from the entropy-coded data when it is empty. */
    private int readBit() throws IOException {
        if (bitCount == 0) {
            bitBuffer = nextEntropyByte();
            bitCount = 8;
        }
        bitCount--;
        return bitBuffer >> bitCount & 1;
    }

    /** Returns the next entropy-coded byte, undoing byte stuffing: a data 0xFF is stored as FF 00, so a 0x00 after
     * 0xFF is dropped, while any other marker inside the data means the scan ended early.
     */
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

    /** Discards the partly read byte and scans forward for the next restart marker (FF D0..D7), consuming it;
     * fails as truncated if none exists. Restart markers byte-align the stream so decoding can resume cleanly.
     */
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

    /** Advances to the next marker: skips stray bytes up to an 0xFF, then any 0xFF fill bytes, and returns the marker
     * code that follows, leaving {@code position} after it. Running out of data is a truncation error.
     */
    private int nextMarker() throws IOException {
        while (position < data.length && u8(position) != 0xFF) position++;
        while (position < data.length && u8(position) == 0xFF) position++;
        if (position >= data.length) throw truncated();
        return u8(position++);
    }

    /** Reads the 2-byte big-endian segment length (which includes its own two bytes), validates it against the data
     * size, and returns the offset just past the segment; leaves {@code position} at the segment payload.
     */
    private int segmentEnd() throws IOException {
        if (position + 2 > data.length) throw truncated();
        int length = u16(position);
        if (length < 2 || position + length > data.length) throw truncated();
        int end = position + length;
        position += 2;
        return end;
    }

    /** Jumps over a segment this decoder does not need, using its declared length. */
    private void skipSegment() throws IOException { position = segmentEnd(); }

    /** Bounds-checked unsigned byte read at an absolute offset; every parse goes through it so truncated input becomes an IOException. */
    private int u8(int at) throws IOException {
        if (at < 0 || at >= data.length) throw truncated();
        return data[at] & 0xFF;
    }

    /** Bounds-checked big-endian unsigned 16-bit read (JPEG's byte order). */
    private int u16(int at) throws IOException { return u8(at) << 8 | u8(at + 1); }

    /** Creates the shared error for input that ends inside a segment or the scan. */
    private static IOException truncated() { return new IOException("The JPEG data is truncated."); }

    /** Canonical Huffman decoding tables built from per-length code counts (T.81 section F.2.2.3). */
    private static final class HuffmanTable {
        final int[] maxCode = new int[17];
        final int[] minCode = new int[17];
        final int[] firstIndex = new int[17];
        final int[] symbols;

        /** Assigns canonical codes length by length: per length, records the first symbol index, the smallest code
         * and the largest code (-1 when that length has none); the code value then doubles for the next length.
         */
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
