package com.audiopile.app.ui.playlist;

import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** Covers playing-row selection and drag/reload behavior without Android playback or hardware. */
public class PlaylistSongListTest {
    @Test public void playbackChangesSelectOnlyTheCurrentOccurrenceAndNullClearsTheHighlight() {
        PlaylistSongList songs = new PlaylistSongList();
        songs.submit(List.of(song("one"), song("two"), song("one")));
        assertEquals(0, songs.setPlaying("one", "first-item", 0));
        assertEquals(2, songs.setPlaying("one", "repeat-item", 1));
        assertEquals(1, songs.setPlaying("two", "second-item", 0));
        assertEquals(-1, songs.setPlaying(null, null, 0));
    }

    @Test public void missingSongsNeverHighlightAnUnrelatedRowAtTheQueueIndex() {
        PlaylistSongList songs = new PlaylistSongList();
        songs.submit(List.of(song("one"), song("two")));
        assertEquals(-1, songs.setPlaying("elsewhere", "external-item", 1));
        assertEquals(1, songs.setPlaying("two", "external-duplicate", 20));
    }

    @Test public void movingThePlayingRowPreservesIntermediateOrderAndSurvivesPlayerTicks() {
        PlaylistSongList songs = new PlaylistSongList();
        PlaylistEntry one = song("one");
        PlaylistEntry two = song("two");
        PlaylistEntry three = song("three");
        PlaylistEntry four = song("four");
        songs.submit(List.of(one, two, three, four));
        songs.setPlaying("one", "playing", 0);
        assertTrue(songs.move(0, 3));
        assertEquals(List.of(two, three, four, one), songs.snapshot());
        assertEquals(3, songs.setPlaying("one", "playing", 0));
        assertTrue(songs.move(3, 0));
        assertEquals(List.of(one, two, three, four), songs.snapshot());
        assertEquals(0, songs.playingPosition());
    }

    @Test public void movingOtherRowsAcrossThePlayingSongKeepsItsHighlightAttached() {
        PlaylistSongList songs = new PlaylistSongList();
        songs.submit(List.of(song("one"), song("two"), song("three"), song("four")));
        songs.setPlaying("three", "playing", 0);
        songs.move(0, 3);
        assertEquals(1, songs.playingPosition());
        songs.move(3, 0);
        assertEquals(2, songs.playingPosition());
    }

    @Test public void reorderedDuplicateSelectionSurvivesReloadedEntryObjects() {
        PlaylistSongList songs = new PlaylistSongList();
        songs.submit(List.of(song("one"), song("two"), song("one")));
        songs.setPlaying("one", "second-occurrence", 1);
        songs.move(2, 0);
        assertEquals(0, songs.setPlaying("one", "second-occurrence", 1));
        songs.submit(List.of(song("one"), song("one"), song("two")));
        assertEquals(0, songs.playingPosition());
        assertEquals(0, songs.setPlaying("one", "second-occurrence", 1));
        assertEquals(1, songs.setPlaying("one", "different-occurrence", 1));
    }

    @Test public void playlistReloadRelocatesThePlayingPathAndClearsRemovedSongs() {
        PlaylistSongList songs = new PlaylistSongList();
        songs.submit(List.of(song("one"), song("two")));
        songs.setPlaying("two", "playing", 0);
        songs.submit(List.of(song("two"), song("one")));
        assertEquals(0, songs.playingPosition());
        songs.submit(List.of(song("one")));
        assertEquals(-1, songs.playingPosition());
        songs.submit(List.of(song("one"), song("two")));
        assertEquals(1, songs.playingPosition());
    }

    @Test public void footerAndStalePositionsCannotReorderSongs() {
        PlaylistSongList songs = new PlaylistSongList();
        List<PlaylistEntry> entries = List.of(song("one"), song("two"));
        songs.submit(entries);
        assertFalse(songs.move(-1, 0));
        assertFalse(songs.move(0, entries.size()));
        assertEquals(entries, songs.snapshot());
    }

    private static PlaylistEntry song(String path) {
        return new PlaylistEntry(path, path, "Artist", 180);
    }
}
