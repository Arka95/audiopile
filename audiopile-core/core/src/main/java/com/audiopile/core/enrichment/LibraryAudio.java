package com.audiopile.core.enrichment;

/**
 * One audio file to fill in: its library path, and the title and artist the host shows for it, used when the file's
 * own tags lack them.
 */
public record LibraryAudio(String path, String title, String artist) {
    /** Replaces null text with empty text. */
    public LibraryAudio {
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
    }
}
