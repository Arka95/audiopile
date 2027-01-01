package com.audiopile.app.playback;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Offline queue tests cover filtered order, duplicate occurrences and immutable selection. */
public class PlaybackQueueTest {
    @Test public void libraryStartsAtSelectedResultAndPreservesFilteredOrder() {
        LibraryTrack first = library("first");
        LibraryTrack selected = library("selected");
        PlaybackQueue queue = PlaybackQueue.library(List.of(first, selected), selected);
        assertEquals(1, queue.selectedIndex());
        assertEquals(List.of("../Music/first.m4a", "../Music/selected.m4a"),
                queue.tracks().stream().map(PlaybackQueue.Track::path).toList());
        assertEquals("selected", queue.tracks().get(1).title());
        assertEquals("Artist", queue.tracks().get(1).artist());
    }

    @Test public void repeatedPlaylistTracksStartAtTheTappedOccurrence() {
        PlaylistEntry repeated = new PlaylistEntry("../Music/song.m4a", "Repeated", "Artist", 120);
        PlaybackQueue queue = PlaybackQueue.playlist(List.of(repeated, repeated), 1);
        assertEquals(1, queue.selectedIndex());
        assertEquals(2, queue.tracks().size());
        assertEquals(queue.tracks().get(0), queue.tracks().get(1));
    }

    @Test public void laterPlaylistEditsDoNotMutateTheActiveSnapshot() {
        ArrayList<PlaylistEntry> entries = new ArrayList<>(List.of(
                PlaylistEntry.fromPath("../Music/one.m4a"), PlaylistEntry.fromPath("../Music/two.m4a")));
        PlaybackQueue queue = PlaybackQueue.playlist(entries, 0);
        entries.clear();
        assertEquals(2, queue.tracks().size());
        assertEquals("one", queue.tracks().get(0).title());
    }

    @Test public void missingSelectionCannotStartTheWrongTrack() {
        assertThrows(IllegalArgumentException.class, () -> PlaybackQueue.library(List.of(library("one")), library("other")));
        assertThrows(IllegalArgumentException.class, () -> PlaybackQueue.playlist(List.of(), 0));
    }

    @Test public void onlineSongKeepsItsLinkAndHasNoLibraryPath() {
        PlaybackQueue queue = PlaybackQueue.online("https://www.youtube.com/watch?v=abcdefghijk", "Song", "Artist");
        PlaybackQueue.Track song = queue.tracks().get(queue.selectedIndex());
        assertTrue(song.isOnline());
        assertEquals("", song.path());
        assertFalse(new PlaybackQueue.Track("../Music/one.m4a", "One", "Artist").isOnline());
    }

    private static LibraryTrack library(String name) {
        return new LibraryTrack("../Music/" + name + ".m4a", name, name, name, "Artist");
    }
}
