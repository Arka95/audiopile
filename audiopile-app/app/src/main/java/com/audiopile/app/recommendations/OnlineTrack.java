package com.audiopile.app.recommendations;

/** Online track identified by its canonical watch URL.
 * Retains explicit music-presentation evidence when title cleanup would otherwise erase it.
 */
public record OnlineTrack(String url, String title, String artist, long durationSeconds, boolean musicPresentation) {
    public OnlineTrack(String url, String title, String artist, long durationSeconds) {
        this(url, title, artist, durationSeconds, false);
    }

    public OnlineTrack {
        url = url == null ? "" : url;
        title = title == null ? "" : title.strip();
        artist = artist == null ? "" : artist.strip();
    }
}
