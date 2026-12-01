package com.audiopile.app.importing;

import java.util.List;

/** Extracted public playlist snapshot and explicit completeness information. */
public record RemotePlaylist(
        Playlist source, String name, List<RemoteTrack> tracks, boolean countVerified, int expectedCount) {
    public RemotePlaylist {
        java.util.Objects.requireNonNull(source);
        if (name == null || name.isBlank() || expectedCount < -1) {
            throw new IllegalArgumentException("The imported playlist metadata is incomplete.");
        }
        tracks = List.copyOf(tracks);
        if (countVerified && expectedCount != tracks.size()) {
            throw new IllegalArgumentException("A verified playlist count must match its tracks.");
        }
    }

    public RemotePlaylist(String url, String name, List<RemoteTrack> tracks, boolean countVerified, int expectedCount) {
        this(new Playlist(url), name, tracks, countVerified, expectedCount);
    }

    public String url() { return source.url(); }
}
