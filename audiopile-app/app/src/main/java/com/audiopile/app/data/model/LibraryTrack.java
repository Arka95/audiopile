package com.audiopile.app.data.model;

import java.util.Objects;

/** Immutable indexed audio metadata shared by library browsing, cover art and playback. */
public final class LibraryTrack {
    private final String relativePlaylistPath;
    private final String displayName;
    private final String libraryPath;
    private final String title;
    private final String artist;
    private final String album;
    private final String albumArtist;
    private final String genre;
    private final long size;
    private final long modified;

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath) {
        this(relativePlaylistPath, displayName, libraryPath, displayName, "");
    }

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath,
                        String title, String artist) {
        this(relativePlaylistPath, displayName, libraryPath, title, artist, 0, 0);
    }

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath,
                        String title, String artist, long size, long modified) {
        this(relativePlaylistPath, displayName, libraryPath, title, artist, "", "", "", size, modified);
    }

    public LibraryTrack(String relativePlaylistPath, String displayName, String libraryPath,
                        String title, String artist, String album, String albumArtist, String genre,
                        long size, long modified) {
        this.relativePlaylistPath = Objects.requireNonNull(relativePlaylistPath, "relativePlaylistPath");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.libraryPath = Objects.requireNonNull(libraryPath, "libraryPath");
        this.title = Objects.requireNonNull(title, "title");
        this.artist = Objects.requireNonNull(artist, "artist");
        this.album = Objects.requireNonNull(album, "album");
        this.albumArtist = Objects.requireNonNull(albumArtist, "albumArtist");
        this.genre = Objects.requireNonNull(genre, "genre");
        this.size = size;
        this.modified = modified;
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
    public String getAlbum() { return album; }
    public String getAlbumArtist() { return albumArtist; }
    public String getGenre() { return genre; }
    public String getCoverArtVersion() { return coverArtVersion(size, modified); }

    /** Names one state of an audio file for cover art caching; blank when the provider reported neither value. */
    public static String coverArtVersion(long size, long modified) {
        return size == 0 && modified == 0 ? "" : size + ":" + modified;
    }
}
