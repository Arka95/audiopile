package com.audiopile.core.model;

import com.audiopile.core.importing.ImportIds;
/** Canonical Audiopile track metadata, independent of provider, persistence and download adapters. */
public record ProviderTrack(
        String trackId, String title, String artist, String album,
        int position, long durationSeconds, String trackUrl,
        String coverArtUrl, String playlistCoverArtUrl) {
    public ProviderTrack(String trackId, String title, String artist, String album,
            int position, long durationSeconds, String trackUrl) {
        this(trackId, title, artist, album, position, durationSeconds, trackUrl, "", "");
    }

    public ProviderTrack {
        trackId = trackId == null ? "" : trackId;
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        album = album == null ? "" : album;
        trackUrl = trackUrl == null ? "" : trackUrl;
        coverArtUrl = coverArtUrl == null ? "" : coverArtUrl;
        playlistCoverArtUrl = playlistCoverArtUrl == null ? "" : playlistCoverArtUrl;
    }

    /** Retain cover art references alongside this recording's existing identity and attribution.
     * Source cover art and the playlist fallback remain distinct until image retrieval.
     */
    public ProviderTrack withCoverArt(String coverArt, String fallback) {
        return new ProviderTrack(trackId, title, artist, album, position, durationSeconds,
                trackUrl, coverArt, fallback);
    }

    /** Match the ID-first track key used by the saved library files; provider namespaces keep non-Amazon identifiers distinct.
     * Metadata-only tracks fall back to normalized title and artist.
     */
    public String identity() {
        return trackId.isBlank()
                ? "title:" + ImportIds.normalized(title) + "\n" + ImportIds.normalized(artist)
                : "id:" + trackId.strip().toLowerCase(java.util.Locale.ROOT);
    }

    public boolean matches(ProviderTrack requested) {
        return requested.trackId().isBlank()
                ? !requested.title().isBlank()
                    && ImportIds.normalized(title).equals(ImportIds.normalized(requested.title()))
                    && ImportIds.normalized(artist).equals(ImportIds.normalized(requested.artist()))
                : !trackId.isBlank() && trackId.strip().equalsIgnoreCase(requested.trackId().strip());
    }
}
