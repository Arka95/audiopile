package com.audiopile.core.model;

import java.util.List;
import java.util.Objects;
/**
 * One entry of a playlist document: the audio path, display metadata and the M3U directives that belong to
 * that occurrence.
 *
 * <p>Immutable. Keeping the original directive lines with the entry means rewriting a playlist (adding
 * metadata or an import key) does not drop what other tools wrote. The import key links the entry to the
 * store's track occurrence that produced it, so repeated tracks stay distinct.
 */
public final class PlaylistEntry {
    private final String path;
    private final String title;
    private final String artist;
    private final long durationSeconds;
    private final String importKey;
    private final List<String> m3uDirectives;

    /** Creates an entry with no import key and no extra directives. */
    public PlaylistEntry(String path, String title, String artist, long durationSeconds) {
        this(path, title, artist, durationSeconds, "");
    }

    /** Creates an entry with an import key and no extra directives. */
    public PlaylistEntry(String path, String title, String artist, long durationSeconds, String importKey) {
        this(path, title, artist, durationSeconds, importKey, List.of());
    }

    /** Full constructor: the path is required; null title, artist or key become empty text and the directive list is copied immutably. */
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

    /** Returns a copy with new title and artist (for entries that had none) and the same path, key and directives. */
    public PlaylistEntry withDisplayMetadata(String title, String artist) {
        return new PlaylistEntry(path, title, artist, durationSeconds, importKey, m3uDirectives);
    }

    /** Returns a copy attributed to the given import key (the store track occurrence), keeping this occurrence's original directives. */
    public PlaylistEntry withImportKey(String key) {
        return new PlaylistEntry(path, title, artist, durationSeconds, key, m3uDirectives);
    }

    /** Creates an entry for a bare path read from a playlist file, with no metadata and unknown (-1) duration. */
    public static PlaylistEntry fromPath(String path) {
        return new PlaylistEntry(path, "", "", -1L);
    }

    public boolean hasMetadata() { return !title.isBlank() || !artist.isBlank(); }

    public String getPath() {
        return path;
    }

    /** Returns the title, or the file name without folder and extension when the entry has none, so every entry has something to display. */
    public String getTitle() {
        return title.isBlank() ? displayNameFromPath(path) : title;
    }

    public String getArtist() {
        return artist;
    }

    public long getDurationSeconds() {
        return durationSeconds;
    }

    /** Returns the text for the M3U extended-info line: {@code artist - title}, or only the title when there is no artist. */
    public String getExtendedTitle() {
        if (artist.isBlank()) {
            return getTitle();
        }
        return artist + " - " + getTitle();
    }

    /** Takes the file name from a path using either separator and strips its last extension (a leading dot is kept as part of the name). */
    private static String displayNameFromPath(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
