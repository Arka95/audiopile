package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.PlaylistType;

/** Persisted remote playlist attribution and its published portable M3U document. */
public record CatalogPlaylist(
        String url, String name, String documentUri, boolean countVerified,
        int expectedCount, long updatedAt, PlaylistType type, long lastSyncedAt) {
    public CatalogPlaylist {
        documentUri = documentUri == null ? "" : documentUri;
        type = type == null ? inferType(url) : type;
    }

    public CatalogPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, inferType(url), 0);
    }

    public CatalogPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt, PlaylistType type) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, type, 0);
    }

    public CatalogPlaylist withDocument(String uri) {
        return new CatalogPlaylist(url, name, uri, countVerified, expectedCount, updatedAt, type, lastSyncedAt);
    }

    public CatalogPlaylist withLastSyncedAt(long timestamp) {
        return new CatalogPlaylist(url, name, documentUri, countVerified, expectedCount, updatedAt, type, timestamp);
    }

    /** Recover provider attribution from legacy URLs without rejecting unrelated stored records.
     * Unsupported or malformed sources retain an explicit unknown type.
     */
    public static PlaylistType inferType(String url) {
        try {
            return PlaylistType.detect(url);
        } catch (IllegalArgumentException | NullPointerException exception) {
            return PlaylistType.UNKNOWN;
        }
    }
}
