package com.audiopile.core.metadata;

import com.audiopile.core.model.ProviderTrack;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
/** ID3v2.3 attribution compatible with Python Mutagen's standard and TXXX frames. */
public final class Mp3AudioMetadata {
    public record Tags(String title, String artist, String album, String trackId, String youtubeUrl) {}
    private static final Tags EMPTY = new Tags("", "", "", "", "");
    private static final int MAX_COVER_ART_TAG_BYTES = 32 * 1024 * 1024;
    private record CoverArtTag(byte[] header, byte[] body, int framesEnd, byte[] picture, int originalBytes) {}

    private Mp3AudioMetadata() {}

    /** Replace owned temporary MP3 tags while preserving the original audio bytes.
     * CSV/Amazon metadata owns title/artist/album and the same two TXXX identifiers as Python.
     */
    public static void write(File file, ProviderTrack track, String youtubeUrl) throws IOException {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        textFrame(frames, "TIT2", track.title());
        textFrame(frames, "TPE1", track.artist());
        textFrame(frames, "TALB", track.album());
        customFrame(frames, "song_id", track.trackId());
        customFrame(frames, "youtube_url", youtubeUrl);
        File temporary = File.createTempFile("tag-", ".mp3", file.getParentFile());
        try (FileInputStream input = new FileInputStream(file);
             FileOutputStream output = new FileOutputStream(temporary)) {
            long skip = existingTagBytes(file);
            skip(input, skip);
            output.write(new byte[]{'I', 'D', '3', 3, 0, 0});
            output.write(synchsafe(frames.size()));
            frames.writeTo(output);
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        } catch (IOException exception) {
            temporary.delete();
            throw exception;
        }
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            temporary.delete();
        }
    }

    /** Read only bounded text frames from Python/Android ID3v2.3 or ID3v2.4 files.
     * Cover art and unrelated frames are streamed past without loading media into memory.
     */
    public static Tags read(InputStream source) throws IOException {
        DataInputStream input = new DataInputStream(source);
        byte[] header = new byte[10];
        try {
            input.readFully(header);
        } catch (EOFException exception) {
            return EMPTY;
        }
        if (header[0] != 'I' || header[1] != 'D' || header[2] != '3'
                || (header[3] != 3 && header[3] != 4)) {
            return EMPTY;
        }
        int remaining = unsynchsafe(header, 6);
        Map<String, String> values = new LinkedHashMap<>();
        if ((header[5] & 0x40) != 0) {
            byte[] size = new byte[4];
            input.readFully(size);
            int extended = header[3] == 4 ? unsynchsafe(size, 0) - 4 : integer(size, 0);
            if (extended < 0 || extended > remaining - 4) {
                throw new IOException("Invalid ID3 extended header.");
            }
            skip(input, extended);
            remaining -= extended + 4;
        }
        while (remaining >= 10) {
            byte[] frame = new byte[10];
            input.readFully(frame);
            remaining -= 10;
            if (frame[0] == 0) {
                break;
            }
            String name = new String(frame, 0, 4, StandardCharsets.ISO_8859_1);
            int size = header[3] == 4 ? unsynchsafe(frame, 4) : integer(frame, 4);
            if (size < 0 || size > remaining) {
                throw new IOException("Invalid ID3 frame length.");
            }
            if (size <= 1048576 && (name.equals("TIT2") || name.equals("TPE1")
                    || name.equals("TALB") || name.equals("TXXX"))) {
                byte[] data = new byte[size];
                input.readFully(data);
                decodeFrame(values, name, data);
            } else {
                skip(input, size);
            }
            remaining -= size;
        }
        return new Tags(values.getOrDefault("TIT2", ""), values.getOrDefault("TPE1", ""),
                values.getOrDefault("TALB", ""), values.getOrDefault("song_id", ""),
                values.getOrDefault("youtube_url", ""));
    }

    /** Read embedded APIC image bytes from bounded ID3v2.3/v2.4 metadata.
     * Unsupported tag layouts fail safely so optional enrichment cannot replace existing cover art.
     */
    public static byte[] readCoverArt(InputStream source) throws IOException {
        return coverArtTag(source).picture();
    }

    /** Add a front-cover APIC frame while retaining every original frame and encoded audio byte.
     * Only the caller's private staging file is replaced after the complete tagged copy is synced.
     */
    public static void addMissingCoverArt(File file, byte[] coverArt) throws IOException {
        CoverArtTag tag;
        try (InputStream input = new FileInputStream(file)) { tag = coverArtTag(input); }
        if (tag.picture().length > 0 || coverArt == null || coverArt.length == 0) return;
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        picture.write(0);
        picture.write("image/jpeg".getBytes(StandardCharsets.ISO_8859_1));
        picture.write(new byte[]{0, 3, 0});
        picture.write(coverArt);
        ByteArrayOutputStream added = new ByteArrayOutputStream();
        frame(added, "APIC", picture.toByteArray(), tag.header()[3]);
        int size = Math.max(tag.body().length, tag.framesEnd() + added.size());
        if (size > MAX_COVER_ART_TAG_BYTES) throw new IOException("The ID3 cover art tag is too large.");
        byte[] header = tag.header().clone();
        System.arraycopy(synchsafe(size), 0, header, 6, 4);
        File temporary = File.createTempFile("mp3-cover-art-", ".mp3", file.getParentFile());
        try {
            try (FileInputStream input = new FileInputStream(file);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                skip(input, tag.originalBytes());
                output.write(header);
                output.write(tag.body(), 0, tag.framesEnd());
                added.writeTo(output);
                output.write(new byte[size - tag.framesEnd() - added.size()]);
                byte[] buffer = new byte[32768];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.getFD().sync();
            }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    /** Parse supported tag framing without decoding or rebuilding unrelated metadata.
     * Extended/unsynchronised layouts remain untouched rather than risking checksums or frame offsets.
     */
    private static CoverArtTag coverArtTag(InputStream source) throws IOException {
        byte[] header = new byte[10];
        int length = 10;
        try { new DataInputStream(source).readFully(header); }
        catch (EOFException incomplete) { length = 0; }
        if (header[0] != 'I' || header[1] != 'D' || header[2] != '3') {
            return new CoverArtTag(new byte[]{'I', 'D', '3', 3, 0, 0, 0, 0, 0, 0},
                    new byte[0], 0, new byte[0], 0);
        }
        if (length != 10 || (header[3] != 3 && header[3] != 4) || (header[5] & 0xdf) != 0) {
            throw new IOException("The ID3 layout cannot be safely enriched.");
        }
        int size = unsynchsafe(header, 6);
        if (size > MAX_COVER_ART_TAG_BYTES) throw new IOException("The ID3 cover art tag is too large.");
        byte[] body = new byte[size];
        new DataInputStream(source).readFully(body);
        int position = 0;
        byte[] picture = new byte[0];
        while (position + 10 <= body.length && body[position] != 0) {
            String name = new String(body, position, 4, StandardCharsets.ISO_8859_1);
            int bytes = header[3] == 4 ? unsynchsafe(body, position + 4) : integer(body, position + 4);
            if (!name.matches("[A-Z0-9]{4}") || bytes < 0 || bytes > body.length - position - 10) {
                throw new IOException("Invalid ID3 cover art frame length.");
            }
            if (name.equals("APIC")) {
                if (body[position + 8] != 0 || body[position + 9] != 0) {
                    throw new IOException("The existing ID3 picture uses unsupported frame flags.");
                }
                picture = picture(body, position + 10, position + 10 + bytes);
            }
            position += 10 + bytes;
        }
        for (int index = position; index < body.length; index++) {
            if (body[index] != 0) throw new IOException("Invalid ID3 cover art padding.");
        }
        return new CoverArtTag(header, body, position, picture, 10 + size);
    }

    /** Separate APIC MIME/type/description fields from the actual embedded image payload.
     * Both single-byte and UTF-16 description terminators are retained and understood.
     */
    private static byte[] picture(byte[] body, int start, int end) throws IOException {
        if (start >= end) throw new IOException("The existing ID3 picture is incomplete.");
        int step = body[start] == 1 || body[start] == 2 ? 2 : 1;
        int mimeEnd = start + 1;
        while (mimeEnd < end && body[mimeEnd] != 0) mimeEnd++;
        for (int index = mimeEnd + 2; index + step <= end; index += step) {
            if (body[index] == 0 && (step == 1 || body[index + 1] == 0)) {
                if (index + step >= end) break;
                return java.util.Arrays.copyOfRange(body, index + step, end);
            }
        }
        throw new IOException("The existing ID3 picture is incomplete.");
    }

    private static void decodeFrame(Map<String, String> values, String name, byte[] data) {
        if (data.length < 2) {
            return;
        }
        Charset encoding = switch (data[0]) {
            case 1 -> StandardCharsets.UTF_16;
            case 2 -> StandardCharsets.UTF_16BE;
            case 3 -> StandardCharsets.UTF_8;
            default -> StandardCharsets.ISO_8859_1;
        };
        if (!name.equals("TXXX")) {
            values.putIfAbsent(name, new String(data, 1, data.length - 1, encoding).split("\u0000", -1)[0]);
            return;
        }
        int step = data[0] == 1 || data[0] == 2 ? 2 : 1;
        for (int index = 1; index + step <= data.length; index += step) {
            if (data[index] == 0 && (step == 1 || data[index + 1] == 0)) {
                String key = new String(data, 1, index - 1, encoding);
                String value = new String(data, index + step, data.length - index - step, encoding)
                        .split("\u0000", -1)[0];
                values.putIfAbsent(key, value);
                break;
            }
        }
    }

    private static long existingTagBytes(File file) throws IOException {
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            byte[] header = new byte[10];
            input.readFully(header);
            if (header[0] != 'I' || header[1] != 'D' || header[2] != '3') {
                return 0;
            }
            long size = 10L + unsynchsafe(header, 6);
            if (header[3] == 4 && (header[5] & 0x10) != 0) {
                size += 10;
            }
            if (size >= file.length()) {
                throw new IOException("The temporary MP3 has no audio after its ID3 header.");
            }
            return size;
        }
    }

    private static void textFrame(ByteArrayOutputStream output, String name, String value) throws IOException {
        if (value.isBlank()) {
            return;
        }
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(1);
        payload.write(value.getBytes(StandardCharsets.UTF_16));
        frame(output, name, payload.toByteArray());
    }

    private static void customFrame(ByteArrayOutputStream output, String name, String value) throws IOException {
        if (value.isBlank()) {
            return;
        }
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(1);
        payload.write(name.getBytes(StandardCharsets.UTF_16));
        payload.write(new byte[]{0, 0});
        payload.write(value.getBytes(StandardCharsets.UTF_16));
        frame(output, "TXXX", payload.toByteArray());
    }

    private static void frame(ByteArrayOutputStream output, String name, byte[] bytes) throws IOException {
        frame(output, name, bytes, 3);
    }

    private static void frame(ByteArrayOutputStream output, String name, byte[] bytes, int version) throws IOException {
        output.write(name.getBytes(StandardCharsets.ISO_8859_1));
        int size = bytes.length;
        output.write(version == 4 ? synchsafe(size)
                : new byte[]{(byte) (size >>> 24), (byte) (size >>> 16), (byte) (size >>> 8), (byte) size});
        output.write(new byte[]{0, 0});
        output.write(bytes);
    }

    private static byte[] synchsafe(int size) {
        return new byte[]{(byte) (size >>> 21 & 127), (byte) (size >>> 14 & 127),
                (byte) (size >>> 7 & 127), (byte) (size & 127)};
    }

    private static int unsynchsafe(byte[] bytes, int offset) {
        return (bytes[offset] & 127) << 21 | (bytes[offset + 1] & 127) << 14
                | (bytes[offset + 2] & 127) << 7 | bytes[offset + 3] & 127;
    }

    private static int integer(byte[] bytes, int offset) {
        return (bytes[offset] & 255) << 24 | (bytes[offset + 1] & 255) << 16
                | (bytes[offset + 2] & 255) << 8 | bytes[offset + 3] & 255;
    }

    private static void skip(InputStream input, long bytes) throws IOException {
        while (bytes > 0) {
            long skipped = input.skip(bytes);
            if (skipped == 0) {
                if (input.read() == -1) {
                    throw new EOFException("Unexpected end of ID3 metadata.");
                }
                skipped = 1;
            }
            bytes -= skipped;
        }
    }
}
