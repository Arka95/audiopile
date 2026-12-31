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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** Reads and writes iTunes-style M4A (MP4) tags and cover art in the {@code moov/udta/meta/ilst} atom tree.
 * Writing never moves media: the updated movie atom is appended at the end of the file and the original is turned
 * into a {@code free} atom of the same size, so absolute chunk offsets stay valid. Reading extracts the tags or the first picture.
 */
final class Mp4AudioMetadata {
    /** Upper bound on a movie atom loaded into memory (32 MiB). */
    private static final int MAX_METADATA = 32 * 1024 * 1024;
    /** An atom header: four-character type, total size including the header, and header length (8, or 16 with a 64-bit size). */
    private record Atom(String type, long size, int header) {}
    private Mp4AudioMetadata() {}

    /** Turns the payload of a movie atom into its replacement, or returns null to leave the file alone. */
    private interface IMovieEdit { byte[] apply(byte[] movie) throws IOException; }
    /** Decides whether an existing ilst item is left out of the rewritten tags. */
    private interface IItemFilter { boolean drops(Map.Entry<String, byte[]> item) throws IOException; }

    /**
     * Writes the tags, replacing the items this app owns. The album artist, genre and picture are replaced only when
     * a new one is given.
     */
    static void write(File file, AudioMetadata.Tags tags, byte[] coverArt) throws IOException {
        List<byte[]> added = new ArrayList<>();
        added.add(box("\u00a9nam", data(tags.title()))); // (c)nam = title, (c)ART = artist, (c)alb = album
        added.add(box("\u00a9ART", data(tags.artist())));
        added.add(box("\u00a9alb", data(tags.album())));
        added.add(custom("song_id", tags.trackId()));
        added.add(custom("youtube_url", tags.youtubeUrl()));
        if (!tags.albumArtist().isBlank()) added.add(box("aART", data(tags.albumArtist())));
        if (!tags.genre().isBlank()) added.add(box("\u00a9gen", data(tags.genre())));
        if (coverArt != null) added.add(cover(coverArt));
        rewrite(file, movie -> updateMovie(movie, item -> owned(item) || switch (item.getKey().split(":", 2)[0]) {
            case "aART" -> !tags.albumArtist().isBlank();
            case "\u00a9gen", "gnre" -> !tags.genre().isBlank();
            case "covr" -> coverArt != null;
            default -> false;
        }, added));
    }

    /**
     * Adds the details and picture the file does not have yet, keeping every existing item that has a value. A genre
     * stored as an ID3 number ({@code gnre}) counts as present. Returns false when nothing was added.
     */
    static boolean fillMissing(File file, AudioDetails details, byte[] coverArt) throws IOException {
        return rewrite(file, movie -> {
            Map<String, String> wanted = new LinkedHashMap<>();
            wanted.put("\u00a9alb", details.album());
            wanted.put("aART", details.albumArtist());
            wanted.put("\u00a9gen", hasItem(movie, "gnre") ? "" : details.genre());
            wanted.values().removeIf(String::isEmpty);
            List<byte[]> added = new ArrayList<>();
            for (var entry : wanted.entrySet()) added.add(box(entry.getKey(), data(entry.getValue())));
            if (coverArt != null && embeddedCoverArt(movie).length == 0) added.add(cover(coverArt));
            return added.isEmpty() ? null
                    : updateMovie(movie, item -> wanted.containsKey(item.getKey().split(":", 2)[0]), added);
        });
    }

    /** Whether any ilst in the movie payload holds an item of the given type. */
    private static boolean hasItem(byte[] containers, String wanted) throws IOException {
        for (var entry : children(containers).entrySet()) {
            String type = entry.getKey().split(":", 2)[0];
            if (type.equals(wanted)) return true;
            if (type.equals("udta") || type.equals("ilst")) {
                if (hasItem(payload(entry.getValue()), wanted)) return true;
            } else if (type.equals("meta") && hasItem(metaChildren(payload(entry.getValue())), wanted)) return true;
        }
        return false;
    }

    /** Appends an edited copy of the movie atom and turns the original moov into equal-sized free space.
     * First it scans top-level atoms, rewriting an open-ended (size 0) atom to an explicit size so the appended
     * moov is not swallowed, and requires ftyp, a non-empty mdat and exactly one moov (fragmented files are rejected).
     * Keeping every earlier byte position avoids corrupting stco/co64 chunk offsets. Returns false, without adding
     * anything, when the edit returns null.
     */
    private static boolean rewrite(File file, IMovieEdit edit) throws IOException {
        try (RandomAccessFile audio = new RandomAccessFile(file, "rw")) {
            long position = 0;
            long moovPosition = -1;
            long moovSize = 0;
            byte[] moov = null;
            boolean brand = false;
            boolean media = false;
            while (position < audio.length()) {
                audio.seek(position);
                boolean unbounded = audio.readInt() == 0; // size 0 means "extends to end of file"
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
            byte[] movie = edit.apply(moov);
            if (movie == null) return false;
            byte[] updated = box("moov", movie);
            audio.seek(audio.length());
            audio.write(updated); // new moov goes after all existing data
            audio.seek(moovPosition);
            audio.writeInt((int) moovSize);
            audio.writeBytes("free"); // keep the old atom's size, only change its type so players skip it
            audio.getFD().sync();
            return true;
        } catch (EOFException truncated) {
            throw new AudioMetadata.InvalidAudioException("Incomplete M4A audio container.");
        }
    }

    /** Streams top-level atoms, skipping everything except the movie atom (bounded to 32 MiB), then collects the
     * title, artist, album, album artist, genre and the song_id/youtube_url freeform items; returns empty Tags when there is no moov.
     */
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

    /** Rebuilds the moov payload with a fresh {@code udta/meta/ilst}: other moov children are copied verbatim,
     * existing udta/meta/ilst content is merged without the items {@code replaced} drops, then the {@code added}
     * items follow. A meta handler (hdlr, 'mdir') is created only if the file lacked one.
     */
    private static byte[] updateMovie(byte[] movie, IItemFilter replaced, List<byte[]> added) throws IOException {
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
                                    if (!replaced.drops(existing)) items.write(existing.getValue());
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
        for (byte[] item : added) items.write(item);
        // hdlr payload: version/flags(4) predefined(4) handler type "mdir"(4) manufacturer "appl"(4) reserved(8) empty name(1).
        byte[] handler = new byte[25];
        System.arraycopy("mdir".getBytes(StandardCharsets.ISO_8859_1), 0, handler, 8, 4);
        System.arraycopy("appl".getBytes(StandardCharsets.ISO_8859_1), 0, handler, 12, 4);
        ByteArrayOutputStream meta = new ByteArrayOutputStream();
        meta.write(new byte[4]); // meta is a full box: version/flags precede its children
        if (!hasHandler) meta.write(box("hdlr", handler));
        meta.write(otherMeta.toByteArray());
        meta.write(box("ilst", items.toByteArray()));
        userData.write(box("meta", meta.toByteArray()));
        result.write(box("udta", userData.toByteArray()));
        return result.toByteArray();
    }

    /** Returns the image bytes of the first {@code covr} item in the file's movie atom, or an empty array if none or no moov.
     * It scans top-level atoms (skipping media), loads only the bounded moov and never interprets image bytes as text.
     * The facade only calls this for .m4a paths.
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

    /** Recursively descends only udta, meta and ilst containers to the {@code covr} item, whose {@code data} atom
     * holds an 8-byte prefix (type + locale) followed by the picture bytes; returns them, or empty if absent.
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

    /** True for an ilst item this app writes and may therefore replace: title, artist or album, or a freeform
     * ({@code ----}) item carrying SONG_ID or YOUTUBE_URL. All other user items are preserved.
     */
    private static boolean owned(Map.Entry<String, byte[]> item) throws IOException {
        String type = item.getKey().split(":", 2)[0];
        if (type.equals("\u00a9nam") || type.equals("\u00a9ART") || type.equals("\u00a9alb")) return true;
        if (!type.equals("----")) return false;
        Map<String, String> values = new LinkedHashMap<>();
        readItem(item, values);
        return values.containsKey("SONG_ID") || values.containsKey("YOUTUBE_URL");
    }

    /** Builds an iTunes freeform item ({@code ----}) with children {@code mean} (namespace com.apple.iTunes),
     * {@code name} (the key) and {@code data} (the value); mean and name are full boxes with 4 version/flags bytes.
     */
    private static byte[] custom(String name, String value) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(box("mean", fullText("com.apple.iTunes")));
        content.write(box("name", fullText(name)));
        content.write(data(value));
        return box("----", content.toByteArray());
    }

    /** Payload of a full box holding UTF-8 text: four zero version/flags bytes followed by the text. */
    private static byte[] fullText(String value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[4]);
        output.write(value.getBytes(StandardCharsets.UTF_8));
        return output.toByteArray();
    }

    /** Builds the {@code covr} item for a JPEG: its {@code data} atom has type 13 (JPEG) and locale 0 before the bytes. */
    private static byte[] cover(byte[] jpeg) throws IOException {
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        image.write(new byte[]{0, 0, 0, 13, 0, 0, 0, 0});
        image.write(jpeg);
        return box("covr", box("data", image.toByteArray()));
    }

    /** Builds an iTunes {@code data} atom for text: type indicator 1 (UTF-8) plus locale 0 in the first 8 bytes, then the text. */
    private static byte[] data(String value) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write(new byte[]{0, 0, 0, 1, 0, 0, 0, 0});
        output.write(value.getBytes(StandardCharsets.UTF_8));
        return box("data", output.toByteArray());
    }

    /** Walks atoms looking for tags: descends into udta and meta (skipping meta's 4 version/flags bytes when present)
     * and hands every item inside an ilst to {@link #readItem}, collecting results into {@code values}.
     */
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

    /** Returns the children area of a meta payload, accepting both the ISO full-box form and the legacy QuickTime
     * form. Only the ISO form begins with four zero version/flags bytes, so those are stripped only when all four are 0.
     */
    private static byte[] metaChildren(byte[] meta) {
        int offset = meta.length >= 4 && meta[0] == 0 && meta[1] == 0 && meta[2] == 0 && meta[3] == 0 ? 4 : 0;
        return java.util.Arrays.copyOfRange(meta, offset, meta.length);
    }

    /** Maps one ilst item to a portable key in {@code values}: (c)nam/(c)ART/(c)alb/aART/(c)gen become
     * TITLE/ARTIST/ALBUM/ALBUM_ARTIST/GENRE, and a
     * freeform item counts only when its {@code mean} is com.apple.iTunes and its {@code name} is song_id or
     * youtube_url. Text is read from the {@code data} atom after its 8-byte prefix; mean/name skip 4 version/flags bytes.
     */
    private static void readItem(Map.Entry<String, byte[]> item, Map<String, String> values) throws IOException {
        String type = item.getKey().split(":", 2)[0];
        String key = switch (type) { case "\u00a9nam" -> "TITLE"; case "\u00a9ART" -> "ARTIST";
            case "\u00a9alb" -> "ALBUM"; case "aART" -> "ALBUM_ARTIST"; case "\u00a9gen" -> "GENRE";
            default -> ""; };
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

    /** Splits a container payload into its child atoms, keyed "type:offset" so repeated types stay distinct and
     * in file order; each value is the complete atom including its header. Invalid lengths throw.
     */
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

    /** Reads an atom header: 32-bit size, 4-byte type, and for size 1 a 64-bit size after the type (header 16 bytes).
     * Size 0 means "to the end of the available bytes". The size must cover the header and fit within {@code available}.
     */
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

    /** Strips an atom's header, returning its content; a 32-bit size field of 1 signals the longer 16-byte header. */
    private static byte[] payload(byte[] box) {
        int offset = box[0] == 0 && box[1] == 0 && box[2] == 0 && box[3] == 1 ? 16 : 8;
        return java.util.Arrays.copyOfRange(box, offset, box.length);
    }

    /** Wraps a payload in a standard atom: 32-bit big-endian size (payload + 8 header bytes), 4-byte type, payload. */
    private static byte[] box(String type, byte[] payload) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(bytes);
        output.writeInt(payload.length + 8);
        output.write(type.getBytes(StandardCharsets.ISO_8859_1));
        output.write(payload);
        return bytes.toByteArray();
    }
}
