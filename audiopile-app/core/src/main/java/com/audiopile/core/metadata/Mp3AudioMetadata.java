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
/** Reads and writes ID3v2 tags in MP3 Audio files: ID3v2.3 text frames (TIT2, TPE1, TALB) plus TXXX user-defined
 * frames for the Track id and source URL, which common taggers also understand. It also extracts and adds an APIC
 * front cover. Writers copy the encoded audio bytes unchanged into a temporary file and replace the original.
 */
public final class Mp3AudioMetadata {
    /** The attribution found in an MP3's ID3 tag; missing values are empty strings. */
    public record Tags(String title, String artist, String album, String trackId, String youtubeUrl,
            String albumArtist, String genre) {}
    private static final Tags EMPTY = new Tags("", "", "", "", "", "", "");
    /** Upper bound on the tag size loaded into memory when handling cover art (32 MiB). */
    private static final int MAX_COVER_ART_TAG_BYTES = 32 * 1024 * 1024;
    /** A parsed ID3 tag for cover art work: its 10-byte header, the tag body, where the frames end and padding
     * begins, the existing picture bytes (empty if none) and the original tag size including the header. */
    private record CoverArtTag(byte[] header, byte[] body, int framesEnd, byte[] picture, int originalBytes) {}

    private Mp3AudioMetadata() {}

    /** Replaces the file's ID3 tag with a fresh ID3v2.3 tag built from the Track (title, artist, album frames, plus
     * song_id and youtube_url TXXX frames; blank values are omitted), then copies the original audio bytes after it.
     * The new file is written to a sibling temporary file, synced, and moved over the original, so a failure
     * leaves the original untouched.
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
            output.write(new byte[]{'I', 'D', '3', 3, 0, 0}); // "ID3", version 2.3.0, no flags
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

    /** Reads only the bounded text frames (TIT2, TPE1, TALB, TPE2 album artist, TCON genre, TXXX up to 1 MiB) from an ID3v2.3 or v2.4 tag; a file
     * without such a tag yields empty Tags. It skips the optional extended header (v2.4 sizes include their own
     * 4 bytes, v2.3 do not), then walks 10-byte frame headers (name, size, flags) until padding or the tag end,
     * validating every size against the remaining tag bytes. Cover art and other frames are streamed past unread.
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
        int remaining = unsynchsafe(header, 6); // tag size (excluding the 10-byte header) is 4 synchsafe bytes
        Map<String, String> values = new LinkedHashMap<>();
        if ((header[5] & 0x40) != 0) { // header flag: extended header present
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
            if (frame[0] == 0) { // zero byte starts the padding area: no more frames
                break;
            }
            String name = new String(frame, 0, 4, StandardCharsets.ISO_8859_1);
            int size = header[3] == 4 ? unsynchsafe(frame, 4) : integer(frame, 4); // v2.4 frame sizes are synchsafe
            if (size < 0 || size > remaining) {
                throw new IOException("Invalid ID3 frame length.");
            }
            if (size <= 1048576 && (name.equals("TIT2") || name.equals("TPE1")
                    || name.equals("TALB") || name.equals("TPE2") || name.equals("TCON")
                    || name.equals("TXXX"))) {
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
                values.getOrDefault("youtube_url", ""), values.getOrDefault("TPE2", ""),
                values.getOrDefault("TCON", ""));
    }

    /** Returns the embedded APIC picture bytes of an ID3v2.3/v2.4 tag, or an empty array if there is none.
     * Layouts this code cannot safely parse (unsynchronisation, extended header, bad frames) throw, so optional
     * enrichment can never be mistaken for "no cover art" and replace an existing picture.
     */
    public static byte[] readCoverArt(InputStream source) throws IOException {
        return coverArtTag(source).picture();
    }

    /** Adds the album (TALB), album artist (TPE2), genre (TCON) and JPEG front cover (APIC) a staging copy does not
     * have yet; returns false when there is nothing to add. New frames are appended after the existing frames, minus
     * the blank ones they replace, and use up existing padding if they fit, otherwise the tag grows; the header size is
     * rewritten, then the tag and the untouched audio bytes are written to a temporary file, synced and moved over
     * the original.
     */
    static boolean fillMissing(File file, AudioDetails details, byte[] coverArt) throws IOException {
        CoverArtTag tag;
        try (InputStream input = new FileInputStream(file)) { tag = coverArtTag(input); }
        Map<String, String> texts = new LinkedHashMap<>();
        texts.put("TALB", details.album());
        texts.put("TPE2", details.albumArtist());
        texts.put("TCON", details.genre());
        texts.values().removeIf(String::isEmpty);
        byte[] kept = withoutBlankFrames(tag, texts);
        ByteArrayOutputStream added = new ByteArrayOutputStream();
        for (var text : texts.entrySet()) {
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            payload.write(1);
            payload.write(text.getValue().getBytes(StandardCharsets.UTF_16));
            frame(added, text.getKey(), payload.toByteArray(), tag.header()[3]);
        }
        if (coverArt != null && tag.picture().length == 0) {
            frame(added, "APIC", coverFrame(coverArt), tag.header()[3]);
        }
        if (added.size() == 0) return false;
        replaceTag(file, tag, kept, added.toByteArray());
        return true;
    }

    /**
     * Returns the tag's frames without the blank text frames that {@code texts} will replace. A frame that has a value,
     * or whose format flags keep it from being read, stays, and its entry is removed from {@code texts}.
     */
    private static byte[] withoutBlankFrames(CoverArtTag tag, Map<String, String> texts) throws IOException {
        byte[] body = tag.body();
        Map<String, byte[]> blank = new LinkedHashMap<>();
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        java.util.List<Map.Entry<String, byte[]>> all = new java.util.ArrayList<>();
        for (int position = 0; position < tag.framesEnd();) {
            String name = new String(body, position, 4, StandardCharsets.ISO_8859_1);
            int bytes = tag.header()[3] == 4 ? unsynchsafe(body, position + 4) : integer(body, position + 4);
            byte[] frame = java.util.Arrays.copyOfRange(body, position, position + 10 + bytes);
            all.add(Map.entry(name, frame));
            if (texts.containsKey(name)) {
                Map<String, String> values = new LinkedHashMap<>();
                decodeFrame(values, name, java.util.Arrays.copyOfRange(frame, 10, frame.length));
                if (frame[9] != 0 || !values.getOrDefault(name, "").isBlank()) texts.remove(name);
            }
            position += 10 + bytes;
        }
        for (var frame : all) if (!texts.containsKey(frame.getKey())) frames.write(frame.getValue());
        return frames.toByteArray();
    }

    /** Builds the payload of an APIC front-cover frame for a JPEG. */
    private static byte[] coverFrame(byte[] coverArt) throws IOException {
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        picture.write(0); // text encoding 0 = ISO-8859-1 for the MIME type and description
        picture.write("image/jpeg".getBytes(StandardCharsets.ISO_8859_1));
        picture.write(new byte[]{0, 3, 0}); // MIME terminator, picture type 3 (front cover), empty description terminator
        picture.write(coverArt);
        return picture.toByteArray();
    }

    /** Writes a tag made of the kept and added frames, then the untouched audio, and moves the result over the file. */
    private static void replaceTag(File file, CoverArtTag tag, byte[] kept, byte[] added) throws IOException {
        int size = Math.max(tag.body().length, kept.length + added.length);
        if (size > MAX_COVER_ART_TAG_BYTES) throw new AudioMetadata.InvalidAudioException("The ID3 cover art tag is too large.");
        byte[] header = tag.header().clone();
        System.arraycopy(synchsafe(size), 0, header, 6, 4);
        File temporary = File.createTempFile("mp3-cover-art-", ".mp3", file.getParentFile());
        try {
            try (FileInputStream input = new FileInputStream(file);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                skip(input, tag.originalBytes());
                output.write(header);
                output.write(kept);
                output.write(added);
                output.write(new byte[size - kept.length - added.length]); // zero padding up to the declared tag size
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

    /** Loads the whole ID3 tag (up to 32 MiB) and walks its frames to find the APIC picture and where padding starts.
     * A file with no ID3 header is treated as an empty v2.3 tag. Only unflagged v2.3/v2.4 tags are accepted
     * (any header flag besides the experimental bit, such as unsynchronisation, an extended header or a footer,
     * is rejected, as are frame flags on APIC and non-zero padding) so rewriting cannot corrupt offsets or checksums.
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
            throw new AudioMetadata.InvalidAudioException("The ID3 layout cannot be safely enriched.");
        }
        int size = unsynchsafe(header, 6);
        if (size > MAX_COVER_ART_TAG_BYTES) throw new AudioMetadata.InvalidAudioException("The ID3 cover art tag is too large.");
        byte[] body = new byte[size];
        new DataInputStream(source).readFully(body);
        int position = 0;
        byte[] picture = new byte[0];
        while (position + 10 <= body.length && body[position] != 0) {
            String name = new String(body, position, 4, StandardCharsets.ISO_8859_1);
            int bytes = header[3] == 4 ? unsynchsafe(body, position + 4) : integer(body, position + 4);
            if (!name.matches("[A-Z0-9]{4}") || bytes < 0 || bytes > body.length - position - 10) {
                throw new AudioMetadata.InvalidAudioException("Invalid ID3 cover art frame length.");
            }
            if (name.equals("APIC")) {
                if (body[position + 8] != 0 || body[position + 9] != 0) {
                    throw new AudioMetadata.InvalidAudioException("The existing ID3 picture uses unsupported frame flags.");
                }
                picture = picture(body, position + 10, position + 10 + bytes);
            }
            position += 10 + bytes;
        }
        for (int index = position; index < body.length; index++) {
            if (body[index] != 0) throw new AudioMetadata.InvalidAudioException("Invalid ID3 cover art padding.");
        }
        return new CoverArtTag(header, body, position, picture, 10 + size);
    }

    /** Extracts the image bytes from an APIC frame payload: text encoding byte, MIME type up to its NUL, one picture-type
     * byte, a description ended by a single NUL (or a double NUL for UTF-16 encodings 1 and 2), then the image data.
     * A frame with no image bytes after the description is reported as incomplete.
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

    /** Decodes one text frame payload into {@code values}, keeping the first value seen per key. The first byte
     * selects the charset (0 ISO-8859-1, 1 UTF-16 with BOM, 2 UTF-16BE, 3 UTF-8); text frames are stored under their
     * frame name, TXXX frames under their description, and only the first NUL-separated string of a value is kept.
     */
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

    /** Returns how many bytes at the file start belong to an existing ID3v2 tag (10-byte header + synchsafe size,
     * plus a 10-byte footer when a v2.4 footer flag is set), or 0 if there is none. A tag that fills the whole
     * file is rejected because no audio would remain.
     */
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

    /** Appends a v2.3 text frame holding the value as UTF-16 with BOM (encoding byte 1); blank values are skipped. */
    private static void textFrame(ByteArrayOutputStream output, String name, String value) throws IOException {
        if (value.isBlank()) {
            return;
        }
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(1);
        payload.write(value.getBytes(StandardCharsets.UTF_16));
        frame(output, name, payload.toByteArray());
    }

    /** Appends a TXXX frame: encoding byte 1, the description (key) in UTF-16, a two-byte NUL terminator, then the
     * value in UTF-16; blank values are skipped.
     */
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

    /** Appends a frame in ID3v2.3 form; overload below selects the version. */
    private static void frame(ByteArrayOutputStream output, String name, byte[] bytes) throws IOException {
        frame(output, name, bytes, 3);
    }

    /** Writes a frame header (4-byte name, 4-byte size, 2 zero flag bytes) and payload; the size is synchsafe in
     * v2.4 and a plain big-endian integer in v2.3.
     */
    private static void frame(ByteArrayOutputStream output, String name, byte[] bytes, int version) throws IOException {
        output.write(name.getBytes(StandardCharsets.ISO_8859_1));
        int size = bytes.length;
        output.write(version == 4 ? synchsafe(size)
                : new byte[]{(byte) (size >>> 24), (byte) (size >>> 16), (byte) (size >>> 8), (byte) size});
        output.write(new byte[]{0, 0});
        output.write(bytes);
    }

    /** Encodes a size as 4 synchsafe bytes: 7 significant bits each, top bit 0, so the tag size can never look like an MPEG sync. */
    private static byte[] synchsafe(int size) {
        return new byte[]{(byte) (size >>> 21 & 127), (byte) (size >>> 14 & 127),
                (byte) (size >>> 7 & 127), (byte) (size & 127)};
    }

    /** Decodes 4 synchsafe bytes (7 bits each, most significant first) at the offset back into an int. */
    private static int unsynchsafe(byte[] bytes, int offset) {
        return (bytes[offset] & 127) << 21 | (bytes[offset + 1] & 127) << 14
                | (bytes[offset + 2] & 127) << 7 | bytes[offset + 3] & 127;
    }

    /** Reads a plain big-endian 32-bit integer (ID3v2.3 frame and extended header sizes); negative for values above 2^31. */
    private static int integer(byte[] bytes, int offset) {
        return (bytes[offset] & 255) << 24 | (bytes[offset + 1] & 255) << 16
                | (bytes[offset + 2] & 255) << 8 | bytes[offset + 3] & 255;
    }

    /** Advances the stream by exactly {@code bytes}, retrying when {@code skip} returns 0 by consuming one byte, and
     * throws {@link EOFException} if the stream ends first.
     */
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
