package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

/** Audio-action path resolution is tested without Android providers or real media. */
public class PlaylistRepositoryTest {
    @Test public void resolvesNestedPortableMusicPathsWithoutLosingNames() throws Exception {
        assertEquals(List.of("Artist", "Song name.mp3"),
                PlaylistRepository.musicSegments("../Music/Artist/Song name.mp3"));
        assertEquals(List.of("Artist", "Song.mp3"),
                PlaylistRepository.musicSegments("..\\music\\Artist\\Song.mp3"));
        assertEquals(List.of("Song.mp3"), PlaylistRepository.musicSegments("../Music/Song.mp3"));
    }

    @Test public void rejectsPathsOutsideTheGrantedMusicTreeAndInvalidSegments() {
        for (String path : List.of("../data/downloaded.json", "/sdcard/Music/Song.mp3",
                "https://example.com/song.mp3", "../Music/../outside.mp3",
                "../Music/Artist/./Song.mp3", "../Music/Artist//Song.mp3", "../Music/")) {
            assertThrows(StorageException.class, () -> PlaylistRepository.musicSegments(path));
        }
    }

    @Test public void favouriteToggleAddsAndRemovesByNormalizedPath() {
        PlaylistEntry existing = PlaylistEntry.fromPath("../Music/Artist/Track.mp3");
        PlaylistEntry other = PlaylistEntry.fromPath("../Music/Other.mp3");

        PlaylistRepository.FavouriteUpdate added = PlaylistRepository.toggleFavouriteEntries(
                List.of(other), existing);
        assertTrue(added.favourite());
        assertEquals(List.of(other, existing), added.entries());

        PlaylistRepository.FavouriteUpdate removed = PlaylistRepository.toggleFavouriteEntries(
                List.of(existing, other), PlaylistEntry.fromPath("..\\music\\artist\\TRACK.mp3"));
        assertFalse(removed.favourite());
        assertEquals(List.of(other), removed.entries());
    }
}
