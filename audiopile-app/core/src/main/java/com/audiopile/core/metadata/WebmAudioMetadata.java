package com.audiopile.core.metadata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
/** Writes and reads Matroska/WebM global text tags (Tags, Tag, SimpleTag elements) in EBML.
 * Writing appends one Tags element at the end of the file and grows the Segment size, so no existing media
 * or Cues/SeekHead byte offsets move. Reading walks the Segment's top-level elements and parses only Tags.
 */
final class WebmAudioMetadata {
    // EBML element IDs (kept with their length-marker bits, as they appear in the file).
    private static final long EBML = 0x1A45DFA3L;
    private static final long SEGMENT = 0x18538067L;
    private static final long TAGS = 0x1254C367L;
    /** Upper bound on a Tags element loaded into memory (2 MiB). */
    private static final int MAX_TAGS = 2 * 1024 * 1024;
    /** An EBML element header: ID, data size (-1 when unknown-length) and the number of bytes the size field used. */
    private record Element(long id, long size, int sizeBytes) {}
    private WebmAudioMetadata() {}

    /** Appends a Tags element to the end of the file and enlarges the Segment to include it.
     * It checks the EBML header and that the Segment is non-empty and (if sized) ends exactly at end of file.
     * The Segment size field keeps its width; if the new size no longer fits it, the field is set to the
     * standard all-ones unknown-length value instead. A blank album artist or genre is left out.
     */
    static void write(File file, AudioMetadata.Tags tags) throws IOException {
        Map<String, String> values = new LinkedHashMap<>(Map.of("TITLE", tags.title(), "ARTIST", tags.artist(),
                "ALBUM", tags.album(), "SONG_ID", tags.trackId(), "YOUTUBE_URL", tags.youtubeUrl()));
        if (!tags.albumArtist().isBlank()) values.put("ALBUM_ARTIST", tags.albumArtist());
        if (!tags.genre().isBlank()) values.put("GENRE", tags.genre());
        append(file, values);
    }

    /**
     * Appends a further Tags element holding only the given details, which the caller has checked are blank in the
     * file; {@link #read} lets a later value replace an earlier blank one. Returns false when there is nothing to add.
     */
    static boolean fillMissing(File file, AudioDetails details) throws IOException {
        if (details.isEmpty()) return false;
        Map<String, String> values = new LinkedHashMap<>();
        values.put("ALBUM", details.album());
        values.put("ALBUM_ARTIST", details.albumArtist());
        values.put("GENRE", details.genre());
        values.values().removeIf(String::isEmpty);
        append(file, values);
        return true;
    }

    /** Appends one Tags element with the given name and value pairs; see {@link #write} for the layout rules. */
    private static void append(File file, Map<String, String> tags) throws IOException {
        try (RandomAccessFile audio = new RandomAccessFile(file, "rw")) {
            Element header = element(audio);
            if (header.id() != EBML || header.size() < 0) throw new AudioMetadata.InvalidAudioException("Invalid WebM header.");
            audio.seek(audio.getFilePointer() + header.size());
            long segmentStart = audio.getFilePointer();
            Element segment = element(audio);
            long dataStart = audio.getFilePointer();
            if (segment.id() != SEGMENT || (segment.size() >= 0 && dataStart + segment.size() != audio.length())) {
                throw new AudioMetadata.InvalidAudioException("Incomplete WebM segment.");
            }
            if (audio.length() <= dataStart) throw new AudioMetadata.InvalidAudioException("The WebM segment is empty.");
            byte[] encoded = tags(tags);
            long previousLength = audio.length();
            audio.seek(previousLength);
            audio.write(encoded);
            if (segment.size() >= 0) {
                long updated = segment.size() + encoded.length;
                long max = (1L << (7 * segment.sizeBytes())) - 1; // all-ones is reserved for "unknown"
                audio.seek(segmentStart + 4); // the 4-byte Segment ID is followed by its size field
                audio.write(size(updated < max ? updated : -1, segment.sizeBytes()));
            }
            audio.getFD().sync();
        } catch (EOFException truncated) {
            throw new AudioMetadata.InvalidAudioException("Incomplete WebM audio container.");
        }
    }

    /** Streams the Segment's children, skipping everything except the Tags element (bounded to 2 MiB) and
     * returning the entries named in {@link AudioMetadata.Tags#from}. Non-WebM data gives empty Tags. An unknown-length
     * Cluster is entered rather than skipped (its sized children are then read as if they were siblings);
     * the remaining Segment length is tracked so malformed sizes fail instead of reading past the Segment.
     */
    static AudioMetadata.Tags read(InputStream source) throws IOException {
        DataInputStream input = new DataInputStream(source);
        Element header = element(input);
        if (header.id() != EBML || header.size() < 0) return AudioMetadata.EMPTY;
        AudioMetadata.skip(input, header.size());
        Element segment = element(input);
        if (segment.id() != SEGMENT) return AudioMetadata.EMPTY;
        Map<String, String> values = new LinkedHashMap<>();
        long remaining = segment.size();
        while (remaining != 0) {
            Element item;
            try { item = element(input); } catch (EOFException end) { break; }
            if (item.size() < 0) {
                if (item.id() != 0x1F43B675L) throw new IOException("Unsupported unbounded WebM element.");
                // An unknown-length Cluster ends at the next Segment-level element.
                // Its individually sized children can be streamed past until Tags.
                if (remaining > 0) {
                    remaining -= idBytes(item.id()) + item.sizeBytes();
                    if (remaining < 0) throw new IOException("Invalid WebM segment length.");
                }
                continue;
            }
            if (item.id() == TAGS) {
                if (item.size() > MAX_TAGS) throw new IOException("WebM tags are too large.");
                byte[] bytes = new byte[(int) item.size()];
                input.readFully(bytes);
                readTags(bytes, values);
            } else AudioMetadata.skip(input, item.size());
            if (remaining > 0) {
                remaining -= idBytes(item.id()) + item.sizeBytes() + item.size();
                if (remaining < 0) throw new IOException("Invalid WebM segment length.");
            }
        }
        return AudioMetadata.Tags.from(values);
    }

    /** Builds one Tags element holding a single Tag whose SimpleTag children are the TagName/TagString pairs of
     * {@code tags} (Matroska IDs 0x7373 Tag, 0x67C8 SimpleTag, 0x45A3 TagName, 0x4487 TagString).
     */
    private static byte[] tags(Map<String, String> tags) throws IOException {
        ByteArrayOutputStream values = new ByteArrayOutputStream();
        for (Map.Entry<String, String> entry : tags.entrySet()) {
            ByteArrayOutputStream simple = new ByteArrayOutputStream();
            simple.write(text(0x45A3, entry.getKey()));
            simple.write(text(0x4487, entry.getValue()));
            values.write(box(0x67C8, simple.toByteArray()));
        }
        return box(TAGS, box(0x7373, values.toByteArray()));
    }

    /** Parses the children of a Tags payload recursively: Tag (0x7373) elements are descended into and SimpleTag
     * (0x67C8) elements are read; each child must be sized and fit within the remaining bytes, otherwise the tag is invalid.
     */
    private static void readTags(byte[] bytes, Map<String, String> values) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
        while (input.available() > 0) {
            Element element = element(input);
            if (element.size() < 0 || element.size() > input.available()) throw new IOException("Invalid WebM tag.");
            byte[] content = new byte[(int) element.size()];
            input.readFully(content);
            if (element.id() == 0x7373) readTags(content, values);
            else if (element.id() == 0x67C8) readSimple(content, values);
        }
    }

    /** Reads a SimpleTag's TagName (0x45A3) and TagString (0x4487) as UTF-8 and stores the pair in {@code values};
     * a blank name is ignored, and a later pair with the same name overwrites an earlier one.
     */
    private static void readSimple(byte[] bytes, Map<String, String> values) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
        String key = "";
        String value = "";
        while (input.available() > 0) {
            Element element = element(input);
            if (element.size() < 0 || element.size() > input.available()) throw new IOException("Invalid WebM text tag.");
            byte[] content = new byte[(int) element.size()];
            input.readFully(content);
            if (element.id() == 0x45A3) key = new String(content, StandardCharsets.UTF_8);
            if (element.id() == 0x4487) value = new String(content, StandardCharsets.UTF_8);
        }
        if (!key.isBlank()) values.put(key, value);
    }

    /** Reads an EBML element header: the ID keeps its length-marker bits (1-4 bytes, length from the first byte's
     * leading zeros), then the size is a 1-8 byte variable-length integer whose marker bit is masked off. An
     * all-ones size means unknown length and is returned as -1.
     */
    private static Element element(java.io.DataInput input) throws IOException {
        int first = input.readUnsignedByte();
        int idLength = width(first, 4);
        long id = first;
        for (int index = 1; index < idLength; index++) id = (id << 8) | input.readUnsignedByte();
        first = input.readUnsignedByte();
        int length = width(first, 8);
        long value = first & (0xff >>> length);
        for (int index = 1; index < length; index++) value = (value << 8) | input.readUnsignedByte();
        long unknown = (1L << (length * 7)) - 1;
        return new Element(id, value == unknown ? -1 : value, length);
    }

    /** Returns the EBML variable-length width, 1..max bytes: the position of the first set bit of the first byte
     * (one leading zero bit per extra byte); a first byte with no set bit in range is invalid.
     */
    private static int width(int first, int max) throws IOException {
        for (int width = 1; width <= max; width++) if ((first & (0x80 >>> (width - 1))) != 0) return width;
        throw new AudioMetadata.InvalidAudioException("Invalid EBML length.");
    }

    /** Builds a UTF-8 string element with the given ID. */
    private static byte[] text(long id, String value) throws IOException {
        return box(id, value.getBytes(StandardCharsets.UTF_8));
    }

    /** Encodes an element: the ID bytes big-endian, a size using the smallest width that can represent the length
     * (all-ones is reserved for "unknown", hence the {@code - 1}), then the content.
     */
    private static byte[] box(long id, byte[] content) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int length = idBytes(id);
        for (int index = length - 1; index >= 0; index--) output.write((int) (id >>> (index * 8)) & 0xff);
        int width = 1;
        while (content.length >= (1L << (width * 7)) - 1) width++;
        output.write(size(content.length, width));
        output.write(content);
        return output.toByteArray();
    }

    /** Number of bytes an element ID occupies (IDs include their own length-marker bits). */
    private static int idBytes(long id) {
        int bytes = 1;
        while ((id >>> (bytes * 8)) != 0) bytes++;
        return bytes;
    }

    /** Encodes a size as a fixed-width EBML variable-length integer: big-endian value bytes with the marker bit
     * for {@code width} set in the first byte; a negative size writes the all-ones unknown-length value.
     */
    private static byte[] size(long size, int width) {
        byte[] result = new byte[width];
        long value = size < 0 ? (1L << (width * 7)) - 1 : size;
        for (int index = width - 1; index >= 0; index--) { result[index] = (byte) value; value >>>= 8; }
        result[0] |= (byte) (0x80 >>> (width - 1));
        return result;
    }
}
