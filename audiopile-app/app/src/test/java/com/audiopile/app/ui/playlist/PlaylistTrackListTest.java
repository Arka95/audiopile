package com.audiopile.app.ui.playlist;

import com.audiopile.core.model.PlaylistEntry;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** Covers playing-row selection and drag/reload behavior without Android playback or hardware. */
public class PlaylistTrackListTest {
    @Test public void playbackChangesSelectOnlyTheCurrentOccurrenceAndNullClearsTheHighlight() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        tracks.submit(List.of(track("one"), track("two"), track("one")));
        assertEquals(0, tracks.setPlaying("one", "first-item", 0));
        assertEquals(2, tracks.setPlaying("one", "repeat-item", 1));
        assertEquals(1, tracks.setPlaying("two", "second-item", 0));
        assertEquals(-1, tracks.setPlaying(null, null, 0));
    }

    @Test public void missingTracksNeverHighlightAnUnrelatedRowAtTheQueueIndex() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        tracks.submit(List.of(track("one"), track("two")));
        assertEquals(-1, tracks.setPlaying("elsewhere", "external-item", 1));
        assertEquals(1, tracks.setPlaying("two", "external-duplicate", 20));
    }

    @Test public void movingThePlayingRowPreservesIntermediateOrderAndSurvivesPlayerTicks() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        PlaylistEntry one = track("one");
        PlaylistEntry two = track("two");
        PlaylistEntry three = track("three");
        PlaylistEntry four = track("four");
        tracks.submit(List.of(one, two, three, four));
        tracks.setPlaying("one", "playing", 0);
        assertTrue(tracks.move(0, 3));
        assertEquals(List.of(two, three, four, one), tracks.snapshot());
        assertEquals(3, tracks.setPlaying("one", "playing", 0));
        assertTrue(tracks.move(3, 0));
        assertEquals(List.of(one, two, three, four), tracks.snapshot());
        assertEquals(0, tracks.playingPosition());
    }

    @Test public void movingOtherRowsAcrossThePlayingTrackKeepsItsHighlightAttached() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        tracks.submit(List.of(track("one"), track("two"), track("three"), track("four")));
        tracks.setPlaying("three", "playing", 0);
        tracks.move(0, 3);
        assertEquals(1, tracks.playingPosition());
        tracks.move(3, 0);
        assertEquals(2, tracks.playingPosition());
    }

    @Test public void reorderedDuplicateSelectionSurvivesReloadedEntryObjects() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        tracks.submit(List.of(track("one"), track("two"), track("one")));
        tracks.setPlaying("one", "second-occurrence", 1);
        tracks.move(2, 0);
        assertEquals(0, tracks.setPlaying("one", "second-occurrence", 1));
        tracks.submit(List.of(track("one"), track("one"), track("two")));
        assertEquals(0, tracks.playingPosition());
        assertEquals(0, tracks.setPlaying("one", "second-occurrence", 1));
        assertEquals(1, tracks.setPlaying("one", "different-occurrence", 1));
    }

    @Test public void playlistReloadRelocatesThePlayingPathAndClearsRemovedTracks() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        tracks.submit(List.of(track("one"), track("two")));
        tracks.setPlaying("two", "playing", 0);
        tracks.submit(List.of(track("two"), track("one")));
        assertEquals(0, tracks.playingPosition());
        tracks.submit(List.of(track("one")));
        assertEquals(-1, tracks.playingPosition());
        tracks.submit(List.of(track("one"), track("two")));
        assertEquals(1, tracks.playingPosition());
    }

    @Test public void footerAndStalePositionsCannotReorderTracks() {
        PlaylistTrackList tracks = new PlaylistTrackList();
        List<PlaylistEntry> entries = List.of(track("one"), track("two"));
        tracks.submit(entries);
        assertFalse(tracks.move(-1, 0));
        assertFalse(tracks.move(0, entries.size()));
        assertEquals(entries, tracks.snapshot());
    }

    private static PlaylistEntry track(String path) {
        return new PlaylistEntry(path, path, "Artist", 180);
    }
}
