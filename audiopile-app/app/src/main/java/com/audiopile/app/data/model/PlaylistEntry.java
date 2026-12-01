package com.audiopile.app.data.model;

import java.util.Objects;

public final class PlaylistEntry {
    private final String path;
    private final String title;
    private final String artist;
    private final long durationSeconds;
    private final String importKey;

    public PlaylistEntry(String path, String title, String artist, long durationSeconds) {
        this(path, title, artist, durationSeconds, "");
    }

    public PlaylistEntry(String path, String title, String artist, long durationSeconds, String importKey) {
        this.path = Objects.requireNonNull(path, "path");
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.durationSeconds = durationSeconds;
        this.importKey = importKey;
    }

    public String getImportKey() { return importKey; }

    public static PlaylistEntry fromPath(String path) {
        return new PlaylistEntry(path, "", "", -1L);
    }

    public boolean hasMetadata() { return !title.isBlank() || !artist.isBlank(); }

    public String getPath() {
        return path;
    }

    public String getTitle() {
        return title.isBlank() ? displayNameFromPath(path) : title;
    }

    public String getArtist() {
        return artist;
    }

    public long getDurationSeconds() {
        return durationSeconds;
    }

    public String getExtendedTitle() {
        if (artist.isBlank()) {
            return getTitle();
        }
        return artist + " - " + getTitle();
    }

    private static String displayNameFromPath(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
