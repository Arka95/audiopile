package com.audiopile.app.recommendations;

/** Online recording identified by its canonical watch URL.
 * Retains explicit music-presentation evidence when title cleanup would otherwise erase it.
 */
public record OnlineSong(String url, String title, String artist, long durationSeconds, boolean musicPresentation) {
    public OnlineSong(String url, String title, String artist, long durationSeconds) {
        this(url, title, artist, durationSeconds, false);
    }

    public OnlineSong {
        url = url == null ? "" : url;
        title = title == null ? "" : title.strip();
        artist = artist == null ? "" : artist.strip();
    }
}
