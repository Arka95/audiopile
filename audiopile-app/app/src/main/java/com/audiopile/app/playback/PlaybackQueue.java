package com.audiopile.app.playback;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistEntry;

import java.util.List;

/** Snapshots visible song order and the selected occurrence independently of Android playback. */
public record PlaybackQueue(List<Track> tracks, int selectedIndex) {
    public record Track(String path, String title, String artist) {}

    public PlaybackQueue {
        tracks = List.copyOf(tracks);
        if (selectedIndex < 0 || selectedIndex >= tracks.size()) {
            throw new IllegalArgumentException("The selected song must belong to the queue.");
        }
    }

    /** Capture the displayed library results without discarding the user's filtered order.
     * The selected row determines where playback starts in this immutable queue.
     */
    public static PlaybackQueue library(List<LibraryTrack> tracks, LibraryTrack selected) {
        return new PlaybackQueue(tracks.stream().map(track -> new Track(track.getRelativePlaylistPath(),
                track.getTitle(), track.getArtist())).toList(), tracks.indexOf(selected));
    }

    /** Capture playlist occurrences, including repeated songs, in their current visible order.
     * The occurrence index distinguishes repeated paths when starting playback.
     */
    public static PlaybackQueue playlist(List<PlaylistEntry> entries, int selectedIndex) {
        return new PlaybackQueue(entries.stream().map(entry -> new Track(
                entry.getPath(), entry.getTitle(), entry.getArtist())).toList(), selectedIndex);
    }
}
