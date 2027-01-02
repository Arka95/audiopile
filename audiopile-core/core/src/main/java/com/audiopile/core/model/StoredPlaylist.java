package com.audiopile.core.model;

import com.audiopile.core.model.Provider;
/**
 * A remote playlist the user imported, with its provider, completeness data and the name of the local playlist
 * its songs are added to.
 *
 * <p>Immutable; the {@code with...} methods return updated copies. Persisted by the store and keyed by
 * {@code url}.
 *
 * @param url source playlist address; the key of the playlist in the store
 * @param name playlist title
 * @param countVerified whether {@code expectedCount} matched the tracks actually read
 * @param expectedCount provider-reported track count, or -1 when unknown
 * @param updatedAt time of the last metadata update in epoch milliseconds, used to pick the newer side when merging stores
 * @param type provider, inferred from the URL when null
 * @param lastSyncedAt time of the last successful sync in epoch milliseconds, 0 if never
 * @param localPlaylist name of the local playlist this remote playlist belongs to; the remote name when blank. Its file
 *     is found by this name in the library's Playlists folder
 */
public record StoredPlaylist(
        String url, String name, boolean countVerified,
        int expectedCount, long updatedAt, Provider type, long lastSyncedAt, String localPlaylist) {
    /** Normalises optional fields: a null type is inferred from the URL and a blank local playlist becomes the remote name. */
    public StoredPlaylist {
        type = type == null ? inferType(url) : type;
        localPlaylist = localPlaylist == null || localPlaylist.isBlank() ? name : localPlaylist;
    }

    /** Creates a playlist whose type is inferred from the URL and which has never synced. */
    public StoredPlaylist(String url, String name, boolean countVerified,
            int expectedCount, long updatedAt) {
        this(url, name, countVerified, expectedCount, updatedAt, inferType(url), 0, "");
    }

    /** Creates a playlist with an explicit type that has never synced. */
    public StoredPlaylist(String url, String name, boolean countVerified,
            int expectedCount, long updatedAt, Provider type) {
        this(url, name, countVerified, expectedCount, updatedAt, type, 0, "");
    }

    /** Returns a copy that belongs to the local playlist with this name. */
    public StoredPlaylist withLocalPlaylist(String localName) {
        return new StoredPlaylist(url, name, countVerified, expectedCount, updatedAt, type, lastSyncedAt,
                localName);
    }

    /**
     * Returns a copy with the details just read from the provider. The local playlist is kept when the remote name
     * changed, so its existing file is still found.
     */
    public StoredPlaylist withRemote(String remoteName, boolean verified, int expected, long timestamp) {
        return new StoredPlaylist(url, remoteName, verified, expected, timestamp, type, lastSyncedAt,
                localPlaylist);
    }

    public StoredPlaylist withLastSyncedAt(long timestamp) {
        return new StoredPlaylist(url, name, countVerified, expectedCount, updatedAt, type, timestamp,
                localPlaylist);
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
