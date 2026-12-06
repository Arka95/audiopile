package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Covers shared search and picker selection across filtering and library refreshes. */
public final class LibrarySongListTest {
    private final LibraryTrack first = track("Come Together", "The Beatles/Come Together.mp3");
    private final LibraryTrack second = track("Halo", "Beyonce/Halo.m4a");

    @Test
    public void searchesTitlesAndPathsIgnoringCaseAndSurroundingWhitespace() {
        LibrarySongList songs = new LibrarySongList("", List.of());
        songs.setTracks(List.of(first, second));
        songs.setQuery("  BEATLES ");
        assertEquals(List.of(first), songs.getVisibleTracks());
        songs.setQuery("hAlO");
        assertEquals(List.of(second), songs.getVisibleTracks());
        songs.setQuery("no matching track");
        assertTrue(songs.getVisibleTracks().isEmpty());
        songs.setQuery(" \t ");
        assertEquals(List.of(first, second), songs.getVisibleTracks());
    }

    @Test
    public void filteringKeepsHiddenSelectionsAndTheirSelectionOrder() {
        LibrarySongList songs = new LibrarySongList("", List.of());
        songs.setTracks(List.of(first, second));
        songs.toggleSelection(first.getRelativePlaylistPath());
        songs.setQuery("halo");
        songs.toggleSelection(second.getRelativePlaylistPath());
        songs.setQuery("");
        assertEquals(List.of(first.getRelativePlaylistPath(), second.getRelativePlaylistPath()),
                songs.getSelectedPaths());
        songs.toggleSelection(first.getRelativePlaylistPath());
        assertEquals(List.of(second.getRelativePlaylistPath()), songs.getSelectedPaths());
    }

    @Test
    public void restoringAndRefreshingPrunesOnlyFilesRemovedFromTheFullLibrary() {
        LibrarySongList songs = new LibrarySongList("halo",
                List.of(first.getRelativePlaylistPath(), second.getRelativePlaylistPath()));
        songs.setTracks(List.of(first, second));
        assertEquals(List.of(second), songs.getVisibleTracks());
        assertEquals(2, songs.getSelectedPaths().size());
        songs.setTracks(List.of(first));
        assertTrue(songs.getVisibleTracks().isEmpty());
        assertEquals(List.of(first.getRelativePlaylistPath()), songs.getSelectedPaths());
        songs.toggleSelection(second.getRelativePlaylistPath());
        assertEquals(List.of(first.getRelativePlaylistPath()), songs.getSelectedPaths());
    }

    @Test
    public void cachedSnapshotKeepsSelectionsUntilTheVerifiedRefreshArrives() {
        LibrarySongList songs = new LibrarySongList("", List.of(second.getRelativePlaylistPath()));
        songs.setCachedTracks(List.of(first));
        assertEquals(List.of(second.getRelativePlaylistPath()), songs.getSelectedPaths());
        songs.setTracks(List.of(first));
        assertTrue(songs.getSelectedPaths().isEmpty());
    }

    @Test
    public void foldersGroupImmediateChildrenAndKeepDirectSongsSeparate() {
        var rootSong = track("Root", "root.mp3");
        var nested = track("Live", "The Beatles/Live/Concert.mp3");
        var songs = new LibrarySongList("", List.of());
        songs.setFolder("Music");
        songs.setTracks(List.of(first, second, rootSong, nested));
        assertEquals(List.of(rootSong), songs.getVisibleTracks());
        assertEquals(1, songs.getTotalCount());
        assertEquals(List.of(new LibrarySongList.Folder("Beyonce", "Music/Beyonce", 1),
                        new LibrarySongList.Folder("The Beatles", "Music/The Beatles", 2)),
                songs.getFolders());
        songs.setFolder("Music/The Beatles");
        assertEquals(List.of(first), songs.getVisibleTracks());
        assertEquals(List.of(new LibrarySongList.Folder("Live", "Music/The Beatles/Live", 1)),
                songs.getFolders());
        songs.setFolder("Music/The Beatles/Live");
        assertEquals(List.of(nested), songs.getVisibleTracks());
        assertTrue(songs.getFolders().isEmpty());
    }

    @Test
    public void folderSearchAndRefreshRespectExactDirectoryBoundaries() {
        var sibling = track("Wrong", "The Beatles 2/wrong.mp3");
        var songs = new LibrarySongList("", List.of());
        songs.setTracks(List.of(first, second, sibling));
        songs.setFolder("Music/The Beatles");
        assertEquals(List.of(first), songs.getVisibleTracks());
        songs.setQuery("beatles 2");
        assertTrue(songs.getVisibleTracks().isEmpty());
        songs.setFolder("Music");
        songs.setQuery("  BEYONCE ");
        assertEquals(List.of(new LibrarySongList.Folder("Beyonce", "Music/Beyonce", 1)), songs.getFolders());
        songs.setTracks(List.of(first));
        assertTrue(songs.getFolders().isEmpty());
        songs.setQuery("");
        assertEquals(List.of(new LibrarySongList.Folder("The Beatles", "Music/The Beatles", 1)), songs.getFolders());
    }

    @Test(expected = IllegalArgumentException.class)
    public void folderBrowsingCannotEscapeMusic() {
        new LibrarySongList("", List.of()).setFolder("Music/../Playlists");
    }

    private static LibraryTrack track(String title, String path) {
        return new LibraryTrack("../Music/" + path, title, "Music/" + path);
    }
}
