package com.audiopile.app.importing;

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
public final class Mp3Metadata {
    public record Tags(String title, String artist, String album, String songId, String youtubeUrl) {}
    private static final Tags EMPTY = new Tags("", "", "", "", "");

    private Mp3Metadata() {}

    /** Replace owned temporary MP3 tags while preserving the original audio bytes.
     * CSV/Amazon metadata owns title/artist/album and the same two TXXX identifiers as Python.
     */
    public static void write(File file, RemoteTrack track, String youtubeUrl) throws IOException {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        textFrame(frames, "TIT2", track.title());
        textFrame(frames, "TPE1", track.artist());
        textFrame(frames, "TALB", track.album());
        customFrame(frames, "song_id", track.songId());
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
     * Artwork and unrelated frames are streamed past without loading media into memory.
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
        output.write(name.getBytes(StandardCharsets.ISO_8859_1));
        int size = bytes.length;
        output.write(new byte[]{(byte) (size >>> 24), (byte) (size >>> 16), (byte) (size >>> 8), (byte) size, 0, 0});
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
