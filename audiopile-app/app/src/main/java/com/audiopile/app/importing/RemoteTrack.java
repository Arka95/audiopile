package com.audiopile.app.importing;

/** Canonical Audiopile song metadata, independent of provider, persistence and download adapters. */
public record RemoteTrack(
        String songId, String title, String artist, String album,
        int position, long durationSeconds, String songUrl,
        String artworkUrl, String playlistArtworkUrl) {
    public RemoteTrack(String songId, String title, String artist, String album,
            int position, long durationSeconds, String songUrl) {
        this(songId, title, artist, album, position, durationSeconds, songUrl, "", "");
    }

    public RemoteTrack {
        songId = songId == null ? "" : songId;
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        album = album == null ? "" : album;
        songUrl = songUrl == null ? "" : songUrl;
        artworkUrl = artworkUrl == null ? "" : artworkUrl;
        playlistArtworkUrl = playlistArtworkUrl == null ? "" : playlistArtworkUrl;
    }

    /** Retain artwork references alongside this recording's existing identity and attribution.
     * Source artwork and the playlist fallback remain distinct until image retrieval.
     */
    public RemoteTrack withArtwork(String artwork, String fallback) {
        return new RemoteTrack(songId, title, artist, album, position, durationSeconds,
                songUrl, artwork, fallback);
    }

    /** Match Python's ID-first song key; provider namespaces keep non-Amazon identifiers distinct.
     * Metadata-only songs fall back to normalized title and artist.
     */
    public String identity() {
        return songId.isBlank()
                ? "title:" + ImportIds.normalized(title) + "\n" + ImportIds.normalized(artist)
                : "id:" + songId.strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** Returns the same Track as core's {@link com.audiopile.core.model.ProviderTrack}, which the library
     * and tag writers use; a temporary bridge until the recommendation download works on core's type.
     */
    public com.audiopile.core.model.ProviderTrack toProvider() {
        return new com.audiopile.core.model.ProviderTrack(songId, title, artist, album, position,
                durationSeconds, songUrl, artworkUrl, playlistArtworkUrl);
    }

    public boolean matches(RemoteTrack requested) {
        return requested.songId().isBlank()
                ? !requested.title().isBlank()
                    && ImportIds.normalized(title).equals(ImportIds.normalized(requested.title()))
                    && ImportIds.normalized(artist).equals(ImportIds.normalized(requested.artist()))
                : !songId.isBlank() && songId.strip().equalsIgnoreCase(requested.songId().strip());
    }
}
