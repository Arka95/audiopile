package com.audiopile.app.importing;

/** Immutable import request containing a source URL and its automatically detected provider type. */
public record Playlist(String url, PlaylistType type) {
    public Playlist(String url) {
        this(url, PlaylistType.detect(url));
    }

    public Playlist {
        url = url.strip();
        if (type != PlaylistType.detect(url)) {
            throw new IllegalArgumentException("The playlist type does not match its URL.");
        }
    }
}
