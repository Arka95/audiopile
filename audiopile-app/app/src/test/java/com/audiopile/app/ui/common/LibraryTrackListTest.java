package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Covers shared search and picker selection across filtering and library refreshes. */
public final class LibraryTrackListTest {
    private final LibraryTrack first = track("Come Together", "The Beatles/Come Together.mp3");
    private final LibraryTrack second = track("Halo", "Beyonce/Halo.m4a");

    @Test
    public void searchesTitlesAndPathsIgnoringCaseAndSurroundingWhitespace() {
        LibraryTrackList tracks = new LibraryTrackList("", List.of());
        tracks.setTracks(List.of(first, second));
        tracks.setQuery("  BEATLES ");
        assertEquals(List.of(first), tracks.getVisibleTracks());
        tracks.setQuery("hAlO");
        assertEquals(List.of(second), tracks.getVisibleTracks());
        tracks.setQuery("no matching track");
        assertTrue(tracks.getVisibleTracks().isEmpty());
        tracks.setQuery(" \t ");
        assertEquals(List.of(first, second), tracks.getVisibleTracks());
    }

    @Test
    public void filteringKeepsHiddenSelectionsAndTheirSelectionOrder() {
        LibraryTrackList tracks = new LibraryTrackList("", List.of());
        tracks.setTracks(List.of(first, second));
        tracks.toggleSelection(first.getRelativePlaylistPath());
        tracks.setQuery("halo");
        tracks.toggleSelection(second.getRelativePlaylistPath());
        tracks.setQuery("");
        assertEquals(List.of(first.getRelativePlaylistPath(), second.getRelativePlaylistPath()),
                tracks.getSelectedPaths());
        tracks.toggleSelection(first.getRelativePlaylistPath());
        assertEquals(List.of(second.getRelativePlaylistPath()), tracks.getSelectedPaths());
    }

    @Test
    public void restoringAndRefreshingPrunesOnlyFilesRemovedFromTheFullLibrary() {
        LibraryTrackList tracks = new LibraryTrackList("halo",
                List.of(first.getRelativePlaylistPath(), second.getRelativePlaylistPath()));
        tracks.setTracks(List.of(first, second));
        assertEquals(List.of(second), tracks.getVisibleTracks());
        assertEquals(2, tracks.getSelectedPaths().size());
        tracks.setTracks(List.of(first));
        assertTrue(tracks.getVisibleTracks().isEmpty());
        assertEquals(List.of(first.getRelativePlaylistPath()), tracks.getSelectedPaths());
        tracks.toggleSelection(second.getRelativePlaylistPath());
        assertEquals(List.of(first.getRelativePlaylistPath()), tracks.getSelectedPaths());
    }

    @Test
    public void cachedSnapshotKeepsSelectionsUntilTheVerifiedRefreshArrives() {
        LibraryTrackList tracks = new LibraryTrackList("", List.of(second.getRelativePlaylistPath()));
        tracks.setCachedTracks(List.of(first));
        assertEquals(List.of(second.getRelativePlaylistPath()), tracks.getSelectedPaths());
        tracks.setTracks(List.of(first));
        assertTrue(tracks.getSelectedPaths().isEmpty());
    }

    @Test
    public void foldersGroupImmediateChildrenAndKeepDirectTracksSeparate() {
        var rootTrack = track("Root", "root.mp3");
        var nested = track("Live", "The Beatles/Live/Concert.mp3");
        var tracks = new LibraryTrackList("", List.of());
        tracks.setFolder("Music");
        tracks.setTracks(List.of(first, second, rootTrack, nested));
        assertEquals(List.of(rootTrack), tracks.getVisibleTracks());
        assertEquals(1, tracks.getTotalCount());
        assertEquals(List.of(new LibraryTrackList.Folder("Beyonce", "Music/Beyonce", 1),
                        new LibraryTrackList.Folder("The Beatles", "Music/The Beatles", 2)),
                tracks.getFolders());
        tracks.setFolder("Music/The Beatles");
        assertEquals(List.of(first), tracks.getVisibleTracks());
        assertEquals(List.of(new LibraryTrackList.Folder("Live", "Music/The Beatles/Live", 1)),
                tracks.getFolders());
        tracks.setFolder("Music/The Beatles/Live");
        assertEquals(List.of(nested), tracks.getVisibleTracks());
        assertTrue(tracks.getFolders().isEmpty());
    }

    @Test
    public void folderSearchAndRefreshRespectExactDirectoryBoundaries() {
        var sibling = track("Wrong", "The Beatles 2/wrong.mp3");
        var tracks = new LibraryTrackList("", List.of());
        tracks.setTracks(List.of(first, second, sibling));
        tracks.setFolder("Music/The Beatles");
        assertEquals(List.of(first), tracks.getVisibleTracks());
        tracks.setQuery("beatles 2");
        assertTrue(tracks.getVisibleTracks().isEmpty());
        tracks.setFolder("Music");
        tracks.setQuery("  BEYONCE ");
        assertEquals(List.of(new LibraryTrackList.Folder("Beyonce", "Music/Beyonce", 1)), tracks.getFolders());
        tracks.setTracks(List.of(first));
        assertTrue(tracks.getFolders().isEmpty());
        tracks.setQuery("");
        assertEquals(List.of(new LibraryTrackList.Folder("The Beatles", "Music/The Beatles", 1)), tracks.getFolders());
    }

    @Test(expected = IllegalArgumentException.class)
    public void folderBrowsingCannotEscapeMusic() {
        new LibraryTrackList("", List.of()).setFolder("Music/../Playlists");
    }

    private static LibraryTrack track(String title, String path) {
        return new LibraryTrack("../Music/" + path, title, "Music/" + path);
    }
}
