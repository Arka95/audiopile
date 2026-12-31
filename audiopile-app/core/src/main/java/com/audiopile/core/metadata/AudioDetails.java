package com.audiopile.core.metadata;

/**
 * The album, album artist and genre that can be added to Audio whose tags lack them. Unknown values are empty strings.
 */
public record AudioDetails(String album, String albumArtist, String genre) {
    public static final AudioDetails NONE = new AudioDetails("", "", "");

    /** Replaces null values with empty text and trims the rest. */
    public AudioDetails {
        album = album == null ? "" : album.strip();
        albumArtist = albumArtist == null ? "" : albumArtist.strip();
        genre = genre == null ? "" : genre.strip();
    }

    /** Keeps only the values that {@code tags} leaves blank, so existing tags are never replaced. */
    public AudioDetails missingFrom(AudioMetadata.Tags tags) {
        return new AudioDetails(tags.album().isBlank() ? album : "",
                tags.albumArtist().isBlank() ? albumArtist : "", tags.genre().isBlank() ? genre : "");
    }

    /** True when there is nothing to add. */
    public boolean isEmpty() {
        return album.isEmpty() && albumArtist.isEmpty() && genre.isEmpty();
    }
}
