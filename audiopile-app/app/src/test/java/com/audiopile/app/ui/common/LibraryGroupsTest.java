package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Covers metadata grouping and filtered playback lists without storage, media or Android execution. */
public class LibraryGroupsTest {
    @Test public void artistsAndGenresMergeCaseVariantsAndRetainMissingMetadata() {
        var first = track("one", "Artist", "Album", "", " Rock ");
        var second = track("two", " artist ", "Album", "", "rock");
        var unknown = track("three", "", "", "", "");
        var tracks = List.of(first, second, unknown);
        for (var kind : List.of(LibraryGroups.Kind.ARTISTS, LibraryGroups.Kind.GENRES)) {
            var groups = LibraryGroups.groups(tracks, kind);
            assertEquals(2, groups.size());
            assertEquals("", groups.get(0).name());
            assertEquals(List.of(unknown), groups.get(0).tracks());
            assertEquals(List.of(first, second), groups.get(1).tracks());
        }
    }

    @Test public void albumsSeparateNamesakesAndKeepAlbumArtistCompilationsTogether() {
        var first = track("one", "Artist A", "Hits", "", "");
        var second = track("two", "Artist B", "Hits", "", "");
        var compilationA = track("three", "Artist A", "Compilation", "Various artists", "");
        var compilationB = track("four", "Artist B", "Compilation", "Various artists", "");
        var groups = LibraryGroups.groups(List.of(first, second, compilationA, compilationB), LibraryGroups.Kind.ALBUMS);
        assertEquals(3, groups.size());
        assertEquals(List.of(compilationA, compilationB), groups.get(0).tracks());
        assertEquals("Various artists", groups.get(0).artist());
        assertEquals("Artist A", groups.get(1).artist());
        assertEquals("Artist B", groups.get(2).artist());
    }

    @Test public void groupSearchUsesMetadataAndDetailsKeepOnlyTheirOwnTracks() {
        var first = track("one", "Artist", "Summer", "", "Rock");
        var second = track("two", "Other", "Winter", "", "Pop");
        var tracks = new LibraryTrackList(" SUMMER ", List.of());
        tracks.setGrouping(LibraryGroups.Kind.ALBUMS, null);
        tracks.setTracks(List.of(first, second));
        assertEquals(1, tracks.getGroups().size());
        assertEquals("Summer", tracks.getGroups().get(0).name());
        assertTrue(tracks.getVisibleTracks().isEmpty());
        var key = tracks.getGroups().get(0).key();
        tracks.setQuery("");
        tracks.setGrouping(LibraryGroups.Kind.ALBUMS, key);
        assertEquals(List.of(first), tracks.getVisibleTracks());
        assertEquals(1, tracks.getTotalCount());
        tracks.setQuery("two");
        assertTrue(tracks.getVisibleTracks().isEmpty());
        tracks.setQuery("");
        tracks.setGrouping(LibraryGroups.Kind.ALBUMS, null);
        assertEquals(2, tracks.getGroups().size());
    }

    @Test public void savedGroupIdentityRestoresWithSearchAndRefreshRemovesStaleTracks() {
        var first = track("one", "Artist", "Album", "", "Rock");
        var second = track("two", "Other", "Album", "", "Pop");
        var savedKey = LibraryGroups.key(first, LibraryGroups.Kind.ARTISTS);
        var restored = new LibraryTrackList("one", List.of());
        restored.setGrouping(LibraryGroups.Kind.ARTISTS, savedKey);
        restored.setTracks(List.of(second, first));
        assertEquals("Artist", restored.getGroupName());
        assertEquals(List.of(first), restored.getVisibleTracks());
        restored.setTracks(List.of(second));
        assertTrue(restored.getVisibleTracks().isEmpty());
    }

    private static LibraryTrack track(String title, String artist, String album, String albumArtist, String genre) {
        return new LibraryTrack("../Music/" + title + ".mp3", title, "Music/" + title + ".mp3",
                title, artist, album, albumArtist, genre, 1, 1);
    }
}
