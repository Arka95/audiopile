package com.audiopile.app.recommendations;

/** Online recording suggested for a playlist; identified by its canonical YouTube watch URL. */
public record OnlineSong(String url, String title, String artist, long durationSeconds) {
    public OnlineSong {
        url = url == null ? "" : url;
        title = title == null ? "" : title.strip();
        artist = artist == null ? "" : artist.strip();
    }
}
