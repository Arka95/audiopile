package com.audiopile.core.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
/**
 * Stable identities and filename signatures shared by the store, library and downloader.
 *
 * <p>Everything here is deterministic and pure: the same input always gives the same output across runs and
 * platforms, because the results are persisted in file names and store keys.
 */
public final class StableIds {
    private StableIds() {}

    /**
     * Normalises text for the fallback title/artist identity: strips the ends, collapses whitespace runs to one
     * space and lowercases with the root locale. Provider track IDs remain the preferred identity.
     */
    public static String normalized(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /**
     * Hashes UTF-8 input into a stable lowercase 64-character SHA-256 hex string.
     * Callers that shorten it use prefixes only for file names, never for track equality.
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

    /**
     * Builds a track ID of the form {@code provider:hex(nativeId)}. The native ID is hex-encoded so it survives
     * readers that case-fold or truncate IDs; the provider prefix prevents collisions between providers.
     */
    public static String providerTrackId(Provider provider, String nativeId) {
        return provider.name().toLowerCase(Locale.ROOT) + ":" + hex(nativeId.getBytes(StandardCharsets.UTF_8));
    }

    /** Encodes each byte as two lowercase hex digits (locale-independent). */
    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte item : bytes) result.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        return result.toString();
    }

    /**
     * Hashes the JSON array {@code [title, artist, album, track ID]} and keeps the first 12 hex characters as
     * the file-name signature. The JSON is built by hand with ASCII-only escapes and {@code ", "} separators so
     * signatures stay identical to those already in existing file names; do not change the format.
     */
    public static String metadataSignature(ProviderTrack track) {
        return hash("[" + asciiJson(track.title()) + ", " + asciiJson(track.artist())
                + ", " + asciiJson(track.album()) + ", " + asciiJson(track.trackId()) + "]")
                .substring(0, 12);
    }

    /** Renders a JSON string literal: quotes, backslashes and control characters get their short escapes, and every character outside printable ASCII becomes a four-digit hex escape per UTF-16 unit, so output is pure ASCII and matches existing signatures. */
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
