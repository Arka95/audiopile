package com.audiopile.core.model;
/** Immutable import request containing a source URL and its automatically detected provider type. */
public record PlaylistLink(String url, Provider type) {
    public PlaylistLink(String url) {
        this(url, Provider.detect(url));
    }

    public PlaylistLink {
        url = url.strip();
        if (type != Provider.detect(url)) {
            throw new IllegalArgumentException("The playlist type does not match its URL.");
        }
    }
}
