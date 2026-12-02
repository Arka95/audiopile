package com.audiopile.app.importing;

import java.util.List;

/** Extracted public playlist snapshot and explicit completeness information. */
public record RemotePlaylist(
        Playlist source, String name, List<RemoteTrack> tracks, boolean countVerified, int expectedCount,
        String artworkUrl) {
    public RemotePlaylist {
        java.util.Objects.requireNonNull(source);
        if (name == null || name.isBlank() || expectedCount < -1) {
            throw new IllegalArgumentException("The imported playlist metadata is incomplete.");
        }
        artworkUrl = artworkUrl == null ? "" : artworkUrl;
        String fallback = artworkUrl;
        tracks = tracks.stream().map(track -> track.playlistArtworkUrl().isBlank()
                ? track.withArtwork(track.artworkUrl(), fallback) : track).toList();
        if (countVerified && expectedCount != tracks.size()) {
            throw new IllegalArgumentException("A verified playlist count must match its tracks.");
        }
    }

    public RemotePlaylist(Playlist source, String name, List<RemoteTrack> tracks,
            boolean countVerified, int expectedCount) {
        this(source, name, tracks, countVerified, expectedCount, "");
    }

    public RemotePlaylist(String url, String name, List<RemoteTrack> tracks, boolean countVerified, int expectedCount) {
        this(new Playlist(url), name, tracks, countVerified, expectedCount, "");
    }

    public RemotePlaylist(String url, String name, List<RemoteTrack> tracks,
            boolean countVerified, int expectedCount, String artworkUrl) {
        this(new Playlist(url), name, tracks, countVerified, expectedCount, artworkUrl);
    }

    public String url() { return source.url(); }
}
