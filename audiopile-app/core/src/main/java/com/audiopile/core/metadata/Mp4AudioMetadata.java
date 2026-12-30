package com.audiopile.core.metadata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
/** Reads/writes iTunes M4A tags and cover art while preserving media bytes and absolute chunk offsets. */
final class Mp4AudioMetadata {
    private static final int MAX_METADATA = 32 * 1024 * 1024;
    private record Atom(String type, long size, int header) {}
    private Mp4AudioMetadata() {}

    /** Append a tagged moov and turn the original moov into equal-sized free space.
     * Preserving all earlier byte positions avoids corrupting stco/co64 audio chunk offsets.
     */
    static void write(File file, AudioMetadata.Tags tags, byte[] coverArt) throws IOException {
        try (RandomAccessFile audio = new RandomAccessFile(file, "rw")) {
            long position = 0;
            long moovPosition = -1;
            long moovSize = 0;
            byte[] moov = null;
            boolean brand = false;
            boolean media = false;
            while (position < audio.length()) {
                audio.seek(position);
                boolean unbounded = audio.readInt() == 0;
                audio.seek(position);
                Atom atom = atom(audio, audio.length() - position);
                if (atom.type().equals("moof")) {
                    throw new AudioMetadata.InvalidAudioException("Fragmented M4A must be prepared before tagging.");
                }
                if (unbounded && !atom.type().equals("moov")) {
                    if (atom.size() > 0xffffffffL) throw new AudioMetadata.InvalidAudioException("Unbounded M4A atom is too large.");
                    audio.seek(position);
                    audio.writeInt((int) atom.size());
                    audio.seek(position + atom.header());
                }
                brand |= atom.type().equals("ftyp");
                media |= atom.type().equals("mdat") && atom.size() > atom.header();
                if (atom.type().equals("moov")) {
                    if (moov != null || atom.size() > MAX_METADATA) throw new AudioMetadata.InvalidAudioException("Invalid M4A movie metadata.");
                    moovPosition = position;
                    moovSize = atom.size();
                    moov = new byte[(int) atom.size() - atom.header()];
                    audio.readFully(moov);
                }
                position += atom.size();
            }
            if (!brand || !media || moov == null) throw new AudioMetadata.InvalidAudioException("Incomplete M4A audio container.");
            if (tags == null && embeddedCoverArt(moov).length > 0) return;
            byte[] updated = box("moov", updateMovie(moov, tags, coverArt));
            audio.seek(audio.length());
            audio.write(updated);
            audio.seek(moovPosition);
            audio.writeInt((int) moovSize);
            audio.writeBytes("free");
            audio.getFD().sync();
        } catch (EOFException truncated) {
            throw new AudioMetadata.InvalidAudioException("Incomplete M4A audio container.");
        }
    }

    static AudioMetadata.Tags read(InputStream source) throws IOException {
        DataInputStream input = new DataInputStream(source);
        while (true) {
            Atom atom;
            try { atom = atom(input, Long.MAX_VALUE); }
            catch (EOFException end) { return AudioMetadata.EMPTY; }
            if (atom.type().equals("moov")) {
                if (atom.size() > MAX_METADATA) throw new IOException("M4A metadata is too large.");
                byte[] movie = new byte[(int) atom.size() - atom.header()];
                input.readFully(movie);
                Map<String, String> values = new LinkedHashMap<>();
                readContainers(movie, values);
                return AudioMetadata.Tags.from(values);
            }
            if (atom.size() == Long.MAX_VALUE) return AudioMetadata.EMPTY;
            AudioMetadata.skip(input, atom.size() - atom.header());
        }
    }

    private static byte[] updateMovie(byte[] movie, AudioMetadata.Tags tags, byte[] coverArt) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        ByteArrayOutputStream userData = new ByteArrayOutputStream();
        ByteArrayOutputStream otherMeta = new ByteArrayOutputStream();
        ByteArrayOutputStream items = new ByteArrayOutputStream();
        boolean hasHandler = false;
        for (Map.Entry<String, byte[]> child : children(movie).entrySet()) {
            if (child.getKey().startsWith("udta:")) {
                for (Map.Entry<String, byte[]> item : children(payload(child.getValue())).entrySet()) {
                    if (!item.getKey().startsWith("meta:")) userData.write(item.getValue());
                    else {
                        byte[] meta = payload(item.getValue());
                        if (meta.length < 4) throw new AudioMetadata.InvalidAudioException("Invalid M4A text metadata.");
                        for (var entry : children(metaChildren(meta)).entrySet()) {
                            if (entry.getKey().startsWith("ilst:")) {
                                for (var existing : children(payload(entry.getValue())).entrySet()) {
                                    boolean replace = tags != null && owned(existing);
                                    if (coverArt != null && existing.getKey().startsWith("covr:")) replace = true;
                                    if (!replace) items.write(existing.getValue());
                                }
                            } else {
                                hasHandler |= entry.getKey().startsWith("hdlr:");
                                otherMeta.write(entry.getValue());
                            }
                        }
                    }
                }
            } else result.write(child.getValue());
        }
        if (tags != null) {
            items.write(box("\u00a9nam", data(tags.title())));
            items.write(box("\u00a9ART", data(tags.artist())));
            items.write(box("\u00a9alb", data(tags.album())));
            items.write(custom("song_id", tags.trackId()));
            items.write(custom("youtube_url", tags.youtubeUrl()));
        }
        if (coverArt != null) {
            ByteArrayOutputStream image = new ByteArrayOutputStream();
            image.write(new byte[]{0, 0, 0, 13, 0, 0, 0, 0});
            image.write(coverArt);
            items.write(box("covr", box("data", image.toByteArray())));
        }
        byte[] handler = new byte[25];
        System.arraycopy("mdir".getBytes(StandardCharsets.ISO_8859_1), 0, handler, 8, 4);
        System.arraycopy("appl".getBytes(StandardCharsets.ISO_8859_1), 0, handler, 12, 4);
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(new byte[4]);
        if (!hasHandler) meta.write(box("hdlr", handler));
        meta.write(otherMeta.toByteArray());
        meta.write(box("ilst", items.toByteArray()));
        userData.write(box("meta", meta.toByteArray()));
        result.write(box("udta", userData.toByteArray()));
        return result.toByteArray();
    }

    /** Read the first standard embedded cover art without interpreting image bytes as text.
     * Unsupported paths are filtered by the facade before bounded M4A metadata traversal.
     */
    static byte[] readCoverArt(InputStream source) throws IOException {
        DataInputStream input = new DataInputStream(source);
        while (true) {
            Atom atom;
            try { atom = atom(input, Long.MAX_VALUE); }
            catch (EOFException end) { return new byte[0]; }
            if (atom.type().equals("moov")) {
                if (atom.size() > MAX_METADATA) throw new IOException("M4A metadata is too large.");
                byte[] movie = new byte[(int) atom.size() - atom.header()];
                input.readFully(movie);
                return embeddedCoverArt(movie);
            }
            if (atom.size() == Long.MAX_VALUE) return new byte[0];
            AudioMetadata.skip(input, atom.size() - atom.header());
        }
    }

    /** Traverse only metadata containers to find the native iTunes cover art data.
     * Existing JPEG or PNG cover art is retained unchanged during missing-cover-art enrichment.
     */
    private static byte[] embeddedCoverArt(byte[] containers) throws IOException {
        for (var entry : children(containers).entrySet()) {
            String type = entry.getKey().split(":", 2)[0];
            byte[] content = payload(entry.getValue());
            if (type.equals("covr")) {
                for (var field : children(content).entrySet()) {
                    byte[] data = payload(field.getValue());
                    if (field.getKey().startsWith("data:") && data.length > 8) {
                        return java.util.Arrays.copyOfRange(data, 8, data.length);
                    }
                }
            } else if (type.equals("udta") || type.equals("ilst") || type.equals("meta")) {
                byte[] found = embeddedCoverArt(type.equals("meta") ? metaChildren(content) : content);
                if (found.length > 0) return found;
            }
        }
        return new byte[0];
    }

    private static boolean owned(Map.Entry<String, byte[]> item) throws IOException {
        String type = item.getKey().split(":", 2)[0];
        if (type.equals("\u00a9nam") || type.equals("\u00a9ART") || type.equals("\u00a9alb")) return true;
        if (!type.equals("----")) return false;
        Map<String, String> values = new LinkedHashMap<>();
        readItem(item, values);
        return values.containsKey("SONG_ID") || values.containsKey("YOUTUBE_URL");
    }

    private static byte[] custom(String name, String value) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(box("mean", fullText("com.apple.iTunes")));
        content.write(box("name", fullText(name)));
        content.write(data(value));
        return box("----", content.toByteArray());
    }

    private static byte[] fullText(String value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[4]);
        output.write(value.getBytes(StandardCharsets.UTF_8));
        return output.toByteArray();
    }

    private static byte[] data(String value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[]{0, 0, 0, 1, 0, 0, 0, 0});
        output.write(value.getBytes(StandardCharsets.UTF_8));
        return box("data", output.toByteArray());
    }

    private static void readContainers(byte[] bytes, Map<String, String> values) throws IOException {
        for (Map.Entry<String, byte[]> child : children(bytes).entrySet()) {
            String type = child.getKey().split(":", 2)[0];
            byte[] content = payload(child.getValue());
            if (type.equals("udta")) readContainers(content, values);
            else if (type.equals("meta") && content.length >= 4) {
                readContainers(metaChildren(content), values);
            } else if (type.equals("ilst")) {
                for (Map.Entry<String, byte[]> item : children(content).entrySet()) readItem(item, values);
            }
        }
    }

    /** Accept ISO full-box metadata and Android muxer's legacy QuickTime metadata layout.
     * Only the ISO layout prefixes its child atoms with four version/flags bytes.
     */
    private static byte[] metaChildren(byte[] meta) {
        int offset = meta.length >= 4 && meta[0] == 0 && meta[1] == 0 && meta[2] == 0 && meta[3] == 0 ? 4 : 0;
        return java.util.Arrays.copyOfRange(meta, offset, meta.length);
    }

    private static void readItem(Map.Entry<String, byte[]> item, Map<String, String> values) throws IOException {
        String type = item.getKey().split(":", 2)[0];
        String key = switch (type) { case "\u00a9nam" -> "TITLE"; case "\u00a9ART" -> "ARTIST";
            case "\u00a9alb" -> "ALBUM"; default -> ""; };
        if (key.isEmpty() && !type.equals("----")) return;
        String value = "";
        String namespace = "";
        for (Map.Entry<String, byte[]> child : children(payload(item.getValue())).entrySet()) {
            byte[] data = payload(child.getValue());
            if (child.getKey().startsWith("name:") && data.length >= 4 && type.equals("----")) {
                String name = new String(data, 4, data.length - 4, StandardCharsets.UTF_8);
                key = name.equals("song_id") ? "SONG_ID" : name.equals("youtube_url") ? "YOUTUBE_URL" : "";
            } else if (child.getKey().startsWith("mean:") && data.length >= 4) {
                namespace = new String(data, 4, data.length - 4, StandardCharsets.UTF_8);
            } else if (child.getKey().startsWith("data:") && data.length >= 8) {
                value = new String(data, 8, data.length - 8, StandardCharsets.UTF_8);
            }
        }
        if (!key.isEmpty() && (!type.equals("----") || namespace.equals("com.apple.iTunes"))) values.put(key, value);
    }

    private static Map<String, byte[]> children(byte[] bytes) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
        int offset = 0;
        while (offset < bytes.length) {
            Atom atom = atom(input, bytes.length - offset);
            byte[] full = java.util.Arrays.copyOfRange(bytes, offset, offset + (int) atom.size());
            AudioMetadata.skip(input, atom.size() - atom.header());
            result.put(atom.type() + ":" + offset, full);
            offset += (int) atom.size();
        }
        return result;
    }

    private static Atom atom(java.io.DataInput input, long available) throws IOException {
        long size = Integer.toUnsignedLong(input.readInt());
        byte[] type = new byte[4];
        input.readFully(type);
        int header = size == 1 ? 16 : 8;
        if (size == 1) size = input.readLong();
        if (size == 0) size = available;
        if (size < header || size > available) throw new AudioMetadata.InvalidAudioException("Invalid M4A atom length.");
        return new Atom(new String(type, StandardCharsets.ISO_8859_1), size, header);
    }

    private static byte[] payload(byte[] box) {
        int offset = box[0] == 0 && box[1] == 0 && box[2] == 0 && box[3] == 1 ? 16 : 8;
        return java.util.Arrays.copyOfRange(box, offset, box.length);
    }

    private static byte[] box(String type, byte[] payload) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(payload.length + 8);
        output.write(type.getBytes(StandardCharsets.ISO_8859_1));
        output.write(payload);
        return bytes.toByteArray();
    }
}
