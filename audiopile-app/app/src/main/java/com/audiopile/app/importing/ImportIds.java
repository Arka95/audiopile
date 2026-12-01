package com.audiopile.app.importing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Stable identities and filename signatures compatible with Python download metadata. */
public final class ImportIds {
    private ImportIds() {}

    /** Normalize whitespace and case for fallback title/artist identities.
     * Amazon song IDs remain the preferred cross-platform identity.
     */
    public static String normalized(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Hash UTF-8 input into a stable lowercase SHA-256 identifier.
     * Shortened callers use prefixes only for filenames, never for song equality.
     */
    public static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return hex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    /** Encode provider-native IDs losslessly for case-folding portable catalog readers.
     * Provider namespaces prevent collisions while the original video/song URL remains readable.
     */
    public static String providerSongId(PlaylistType provider, String nativeId) {
        return provider.name().toLowerCase(Locale.ROOT) + ":" + hex(nativeId.getBytes(StandardCharsets.UTF_8));
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte item : bytes) result.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        return result.toString();
    }

    /** Reproduce Python json.dumps((title, artist, album, song_id)) hashing.
     * ASCII JSON escapes and separator spaces preserve existing filename signatures.
     */
    public static String metadataSignature(RemoteTrack track) {
        return hash("[" + asciiJson(track.title()) + ", " + asciiJson(track.artist())
                + ", " + asciiJson(track.album()) + ", " + asciiJson(track.songId()) + "]")
                .substring(0, 12);
    }

    private static String asciiJson(String value) {
        StringBuilder json = new StringBuilder("\"");
        for (char character : value.toCharArray()) {
            switch (character) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (character < 32 || character >= 127) {
                        json.append(String.format(Locale.ROOT, "\\u%04x", (int) character));
                    } else {
                        json.append(character);
                    }
                }
            }
        }
        return json.append('"').toString();
    }
}
