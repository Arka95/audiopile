package com.audiopile.core.model;

import java.util.List;
/**
 * Extracted public playlist snapshot and explicit completeness information.
 *
 * <p>Built by importers from a provider page. The constructor validates the metadata and copies the playlist
 * cover art onto every track that lacks its own fallback, so later stages need not look at the playlist again.
 *
 * @param source link the playlist was fetched from
 * @param name non-blank playlist title
 * @param tracks tracks in provider order
 * @param countVerified whether {@code expectedCount} was confirmed against the provider's own total
 * @param expectedCount provider-reported track count, or -1 when unknown
 * @param coverArtUrl playlist-level picture address, empty when none
 */
public record ProviderPlaylist(
        PlaylistLink source, String name, List<ProviderTrack> tracks, boolean countVerified, int expectedCount,
        String coverArtUrl) {
    /**
     * Validates the snapshot and applies the playlist cover art as each track's fallback when it has none.
     *
     * @throws IllegalArgumentException if the name is blank, the count is below -1, or a verified count differs from the track count
     */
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
