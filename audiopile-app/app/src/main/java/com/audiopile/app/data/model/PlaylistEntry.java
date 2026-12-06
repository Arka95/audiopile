package com.audiopile.app.data.model;

import java.util.List;
import java.util.Objects;

/** One playlist occurrence, including the M3U directives belonging to that occurrence. */
public final class PlaylistEntry {
    private final String path;
    private final String title;
    private final String artist;
    private final long durationSeconds;
    private final String importKey;
    private final List<String> m3uDirectives;

    public PlaylistEntry(String path, String title, String artist, long durationSeconds) {
        this(path, title, artist, durationSeconds, "");
    }

    public PlaylistEntry(String path, String title, String artist, long durationSeconds, String importKey) {
        this(path, title, artist, durationSeconds, importKey, List.of());
    }

    public PlaylistEntry(String path, String title, String artist, long durationSeconds,
                         String importKey, List<String> m3uDirectives) {
        this.path = Objects.requireNonNull(path, "path");
        this.title = title == null ? "" : title;
        this.artist = artist == null ? "" : artist;
        this.durationSeconds = durationSeconds;
        this.importKey = importKey == null ? "" : importKey;
        this.m3uDirectives = List.copyOf(m3uDirectives);
    }

    public String getImportKey() { return importKey; }
    public List<String> getM3uDirectives() { return m3uDirectives; }

    /** Fill display metadata without discarding the original occurrence directives. */
    public PlaylistEntry withDisplayMetadata(String title, String artist) {
        return new PlaylistEntry(path, title, artist, durationSeconds, importKey, m3uDirectives);
    }

    /** Add publication attribution while retaining this occurrence's original directives. */
    public PlaylistEntry withImportKey(String key) {
        return new PlaylistEntry(path, title, artist, durationSeconds, key, m3uDirectives);
    }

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
