package com.audiopile.core.model;

import com.audiopile.core.model.Provider;
/**
 * A remote playlist the user imported, with its provider, completeness data and the portable M3U file that
 * was published for it.
 *
 * <p>Immutable; the {@code with...} methods return updated copies. Persisted by the store and keyed by
 * {@code url}.
 *
 * @param url source playlist address; the key of the playlist in the store
 * @param name playlist title
 * @param documentUri location of the published M3U playlist file, empty until published
 * @param countVerified whether {@code expectedCount} matched the tracks actually read
 * @param expectedCount provider-reported track count, or -1 when unknown
 * @param updatedAt time of the last metadata update in epoch milliseconds, used to pick the newer side when merging stores
 * @param type provider, inferred from the URL when null
 * @param lastSyncedAt time of the last successful sync in epoch milliseconds, 0 if never
 */
public record StoredPlaylist(
        String url, String name, String documentUri, boolean countVerified,
        int expectedCount, long updatedAt, Provider type, long lastSyncedAt) {
    /** Normalises optional fields: a null document URI becomes empty and a null type is inferred from the URL. */
    public StoredPlaylist {
        documentUri = documentUri == null ? "" : documentUri;
        type = type == null ? inferType(url) : type;
    }

    /** Creates a playlist whose type is inferred from the URL and which has never synced. */
    public StoredPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, inferType(url), 0);
    }

    /** Creates a playlist with an explicit type that has never synced. */
    public StoredPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt, Provider type) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, type, 0);
    }

    public StoredPlaylist withDocument(String uri) {
        return new StoredPlaylist(url, name, uri, countVerified, expectedCount, updatedAt, type, lastSyncedAt);
    }

    public StoredPlaylist withLastSyncedAt(long timestamp) {
        return new StoredPlaylist(url, name, documentUri, countVerified, expectedCount, updatedAt, type, timestamp);
    }

    /**
     * Recovers the provider from a stored URL without ever throwing, so old or odd records still load. A
     * malformed, null or unsupported URL yields {@link Provider#UNKNOWN}.
     */
    public static Provider inferType(String url) {
        try {
            return Provider.detect(url);
        } catch (IllegalArgumentException | NullPointerException exception) {
            return Provider.UNKNOWN;
        }
    }
}
