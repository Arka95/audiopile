package com.audiopile.core.model;

import com.audiopile.core.model.Provider;
/** Persisted remote playlist attribution and its published portable M3U document. */
public record StoredPlaylist(
        String url, String name, String documentUri, boolean countVerified,
        int expectedCount, long updatedAt, Provider type, long lastSyncedAt) {
    public StoredPlaylist {
        documentUri = documentUri == null ? "" : documentUri;
        type = type == null ? inferType(url) : type;
    }

    public StoredPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, inferType(url), 0);
    }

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

    /** Recover provider attribution from legacy URLs without rejecting unrelated stored records.
     * Unsupported or malformed sources retain an explicit unknown type.
     */
    public static Provider inferType(String url) {
        try {
            return Provider.detect(url);
        } catch (IllegalArgumentException | NullPointerException exception) {
            return Provider.UNKNOWN;
        }
    }
}
