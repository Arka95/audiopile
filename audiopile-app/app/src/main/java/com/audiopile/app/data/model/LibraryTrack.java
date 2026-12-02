package com.audiopile.app.data.model;

import java.util.Objects;

public final class LibraryTrack {
    private final String relativePlaylistPath;
    private final String displayName;
    private final String libraryPath;
    private final String title;
    private final String artist;

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath) {
        this(relativePlaylistPath, displayName, libraryPath, displayName, "");
    }

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath,
                        String title, String artist) {
        this.relativePlaylistPath = Objects.requireNonNull(relativePlaylistPath, "relativePlaylistPath");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.libraryPath = Objects.requireNonNull(libraryPath, "libraryPath");
        this.title = Objects.requireNonNull(title, "title");
        this.artist = Objects.requireNonNull(artist, "artist");
    }

    public String getRelativePlaylistPath() {
        return relativePlaylistPath;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getLibraryPath() {
        return libraryPath;
    }

    public String getTitle() { return title; }
    public String getArtist() { return artist; }
}
