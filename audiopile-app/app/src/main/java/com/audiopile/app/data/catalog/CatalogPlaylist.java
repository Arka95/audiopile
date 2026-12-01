package com.audiopile.app.data.catalog;

/** Persisted remote playlist attribution and its published portable M3U document. */
public record CatalogPlaylist(
        String url, String name, String documentUri, boolean countVerified,
        int expectedCount, long updatedAt) {
    public CatalogPlaylist {
        documentUri = documentUri == null ? "" : documentUri;
    }

    public CatalogPlaylist withDocument(String uri) {
        return new CatalogPlaylist(url, name, uri, countVerified, expectedCount, updatedAt);
    }
}
