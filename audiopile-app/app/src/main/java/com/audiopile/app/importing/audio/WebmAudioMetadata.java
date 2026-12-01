package com.audiopile.app.importing.audio;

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

/** Appends standard Matroska text tags without changing existing WebM media or cue/seek offsets. */
final class WebmAudioMetadata {
    private static final long EBML = 0x1A45DFA3L;
    private static final long SEGMENT = 0x18538067L;
    private static final long TAGS = 0x1254C367L;
    private static final int MAX_TAGS = 2 * 1024 * 1024;
    private record Element(long id, long size, int sizeBytes) {}
    private WebmAudioMetadata() {}

    /** Extend the owning Segment with global text tags and preserve every existing media position.
     * If its length cannot fit the existing size field, use the standard unknown-length Segment form.
     */
    static void write(File file, AudioMetadata.Tags tags) throws IOException {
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
                long max = (1L << (7 * segment.sizeBytes())) - 1;
                audio.seek(segmentStart + 4);
                audio.write(size(updated < max ? updated : -1, segment.sizeBytes()));
            }
            audio.getFD().sync();
        } catch (EOFException truncated) {
            throw new AudioMetadata.InvalidAudioException("Incomplete WebM audio container.");
        }
    }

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

    private static byte[] tags(AudioMetadata.Tags tags) throws IOException {
        ByteArrayOutputStream values = new ByteArrayOutputStream();
        for (Map.Entry<String, String> entry : Map.of("TITLE", tags.title(), "ARTIST", tags.artist(),
                "ALBUM", tags.album(), "SONG_ID", tags.songId(), "YOUTUBE_URL", tags.youtubeUrl()).entrySet()) {
            ByteArrayOutputStream simple = new ByteArrayOutputStream();
            simple.write(text(0x45A3, entry.getKey()));
            simple.write(text(0x4487, entry.getValue()));
            values.write(box(0x67C8, simple.toByteArray()));
        }
        return box(TAGS, box(0x7373, values.toByteArray()));
    }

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

    private static int width(int first, int max) throws IOException {
        for (int width = 1; width <= max; width++) if ((first & (0x80 >>> (width - 1))) != 0) return width;
        throw new AudioMetadata.InvalidAudioException("Invalid EBML length.");
    }

    private static byte[] text(long id, String value) throws IOException {
        return box(id, value.getBytes(StandardCharsets.UTF_8));
    }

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

    private static int idBytes(long id) {
        int bytes = 1;
        while ((id >>> (bytes * 8)) != 0) bytes++;
        return bytes;
    }

    private static byte[] size(long size, int width) {
        byte[] result = new byte[width];
        long value = size < 0 ? (1L << (width * 7)) - 1 : size;
        for (int index = width - 1; index >= 0; index--) { result[index] = (byte) value; value >>>= 8; }
        result[0] |= (byte) (0x80 >>> (width - 1));
        return result;
    }
}
