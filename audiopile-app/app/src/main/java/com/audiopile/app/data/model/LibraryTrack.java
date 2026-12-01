package com.audiopile.app.data.model;

import java.util.Objects;

public final class LibraryTrack {
    private final String relativePlaylistPath;
    private final String displayName;
    private final String libraryPath;

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath) {
        this.relativePlaylistPath = Objects.requireNonNull(relativePlaylistPath, "relativePlaylistPath");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.libraryPath = Objects.requireNonNull(libraryPath, "libraryPath");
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
}
