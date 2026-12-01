package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.PlaylistType;

/** Persisted remote playlist attribution and its published portable M3U document. */
public record CatalogPlaylist(
        String url, String name, String documentUri, boolean countVerified,
        int expectedCount, long updatedAt, PlaylistType type) {
    public CatalogPlaylist {
        documentUri = documentUri == null ? "" : documentUri;
        type = type == null ? inferType(url) : type;
    }

    public CatalogPlaylist(String url, String name, String documentUri, boolean countVerified,
            int expectedCount, long updatedAt) {
        this(url, name, documentUri, countVerified, expectedCount, updatedAt, inferType(url));
    }

    public CatalogPlaylist withDocument(String uri) {
        return new CatalogPlaylist(url, name, uri, countVerified, expectedCount, updatedAt, type);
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
