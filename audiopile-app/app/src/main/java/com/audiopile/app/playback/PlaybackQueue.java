package com.audiopile.app.playback;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

import java.util.List;

/** Snapshots visible track order and the selected occurrence independently of Android playback. */
public record PlaybackQueue(List<Track> tracks, int selectedIndex) {
    /** One queued song: a library path, or the watch URL of an online song (then the path is empty). */
    public record Track(String path, String title, String artist, String onlineUrl) {
        public Track(String path, String title, String artist) { this(path, title, artist, ""); }

        public boolean isOnline() { return !onlineUrl.isEmpty(); }
    }

    public PlaybackQueue {
        tracks = List.copyOf(tracks);
        if (selectedIndex < 0 || selectedIndex >= tracks.size()) {
            throw new IllegalArgumentException("The selected song must belong to the queue.");
        }
    }

    /** Creates a queue with one online song, which plays from its source without being saved. */
    public static PlaybackQueue online(String url, String title, String artist) {
        return new PlaybackQueue(List.of(new Track("", title, artist, url)), 0);
    }

    /** Capture the displayed library results without discarding the user's filtered order.
     * The selected row determines where playback starts in this immutable queue.
     */
    public static PlaybackQueue library(List<LibraryTrack> tracks, LibraryTrack selected) {
        return new PlaybackQueue(tracks.stream().map(track -> new Track(track.getRelativePlaylistPath(),
                track.getTitle(), track.getArtist())).toList(), tracks.indexOf(selected));
    }

    /** Capture playlist occurrences, including repeated tracks, in their current visible order.
     * The occurrence index distinguishes repeated paths when starting playback.
     */
    public static PlaybackQueue playlist(List<PlaylistEntry> entries, int selectedIndex) {
        return new PlaybackQueue(entries.stream().map(entry -> new Track(
                entry.getPath(), entry.getTitle(), entry.getArtist())).toList(), selectedIndex);
    }
}
