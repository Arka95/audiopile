package com.audiopile.core.model;

import java.util.List;
/** Extracted public playlist snapshot and explicit completeness information. */
public record ProviderPlaylist(
        PlaylistLink source, String name, List<ProviderTrack> tracks, boolean countVerified, int expectedCount,
        String coverArtUrl) {
    public ProviderPlaylist {
        java.util.Objects.requireNonNull(source);
        if (name == null || name.isBlank() || expectedCount < -1) {
            throw new IllegalArgumentException("The imported playlist metadata is incomplete.");
        }
        coverArtUrl = coverArtUrl == null ? "" : coverArtUrl;
        String fallback = coverArtUrl;
        tracks = tracks.stream().map(track -> track.playlistCoverArtUrl().isBlank()
                ? track.withCoverArt(track.coverArtUrl(), fallback) : track).toList();
        if (countVerified && expectedCount != tracks.size()) {
            throw new IllegalArgumentException("A verified playlist count must match its tracks.");
        }
    }

    public ProviderPlaylist(PlaylistLink source, String name, List<ProviderTrack> tracks,
            boolean countVerified, int expectedCount) {
        this(source, name, tracks, countVerified, expectedCount, "");
    }

    public ProviderPlaylist(String url, String name, List<ProviderTrack> tracks, boolean countVerified, int expectedCount) {
        this(new PlaylistLink(url), name, tracks, countVerified, expectedCount, "");
    }

    public ProviderPlaylist(String url, String name, List<ProviderTrack> tracks,
            boolean countVerified, int expectedCount, String coverArtUrl) {
        this(new PlaylistLink(url), name, tracks, countVerified, expectedCount, coverArtUrl);
    }

    public String url() { return source.url(); }
}
