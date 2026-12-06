package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.PlaylistType;
import org.junit.Test;

import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

/** Portable CSV contract: quoting, legacy Python rows, checkpoint recovery and failed writes. */
public class CsvCatalogStoreTest {
    @Test public void quotedMultilineAndUnicodeFieldsRoundTrip() throws Exception {
        List<String> columns = List.of("song_title", "artist_name");
        Map<String, String> row = Map.of("song_title", "A \"song\",\nPart 2", "artist_name", "Beyonc\u00e9");
        assertEquals(List.of(row), CsvCodec.read(CsvCodec.write(columns, List.of(row)), columns));
        assertThrows(IOException.class, () -> CsvCodec.read("song_title,artist_name\r\n\"unfinished,artist"));
        assertThrows(IOException.class, () -> CsvCodec.read("song_title,song_title\r\none,two"));
    }

    @Test public void readsPythonAttributionAndRetainsRepeatedOccurrences() throws Exception {
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvCatalogStore.SONG_FILE,
                "song_id,song_title,artist_name,playlist_url,playlist_name,playlist_position,duration\r\n"
                + "ID,Title,Artist,https://music.amazon.in/playlists/X,Name,1,03:20\r\n"
                + "ID,Title,Artist,https://music.amazon.in/playlists/X,Name,2,03:20\r\n");
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertEquals(1, store.playlists().size());
            List<CatalogSong> songs = store.songs("https://music.amazon.in/playlists/X");
            assertEquals(2, songs.size());
            assertNotEquals(songs.get(0).key(), songs.get(1).key());
            assertEquals(200, songs.get(0).track().durationSeconds());
            store.putSong(songs.get(0).completed("video", "../Music/song.mp3"));
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertEquals("../Music/song.mp3", store.downloaded(
                    new RemoteTrack("ID", "Renamed", "", "", 0, -1, "")).localPath());
        }
    }

    @Test public void appleAttributionUsesTheSamePortableCatalogWithoutChangingAmazonIds() throws Exception {
        Map<String, String> disk = new HashMap<>();
        String url = "https://music.apple.com/us/playlist/example/pl.example";
        RemoteTrack track = new RemoteTrack("apple:123", "Title", "Artist", "Album", 1, 200,
                "https://music.apple.com/us/song/title/123");
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.putPlaylist(new CatalogPlaylist(url, "Apple playlist", "", true, 1, 0));
            store.putSong(CatalogSong.pending("apple-key", url, track)
                    .completed("https://www.youtube.com/watch?v=abcdefghijk", "../Music/song.mp3"));
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertEquals(track, store.songs(url).get(0).track());
            assertNotNull(store.downloaded(track));
            assertNull(store.downloaded(new RemoteTrack("123", "Title", "Artist", "Album", 1, 200, "")));
        }
    }

    @Test public void failedWriteDoesNotAdvanceInMemoryCheckpoint() throws Exception {
        try (CsvCatalogStore store = new CsvCatalogStore(files(new HashMap<>(), true))) {
            assertThrows(IOException.class, () -> store.putPlaylist(
                    new CatalogPlaylist("url", "Name", "", false, -1, 0)));
            assertTrue(store.playlists().isEmpty());
        }
    }

    @Test public void artworkReferencesRoundTripWithoutChangingIdentityOrDownloadCheckpoints() throws Exception {
        Map<String, String> disk = new HashMap<>();
        String url = "https://music.amazon.in/playlists/X";
        RemoteTrack original = new RemoteTrack("ID", "Title", "Artist", "Album", 2, 200, "");
        RemoteTrack decorated = original.withArtwork("https://images.example/song.jpg",
                "https://images.example/playlist.jpg");
        CatalogSong saved = CatalogSong.pending("key", url, original).beginAttempt("run")
                .completed("video", "../Music/original.m4a").markPublished().withArtwork(decorated);
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.putPlaylist(new CatalogPlaylist(url, "Playlist", "", true, 1, 0));
            store.putSong(saved);
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertEquals(saved, store.songs(url).get(0));
            assertEquals(original.identity(), decorated.identity());
            assertEquals(com.audiopile.app.importing.ImportIds.metadataSignature(original),
                    com.audiopile.app.importing.ImportIds.metadataSignature(decorated));
            assertEquals(saved, store.downloaded(original));
        }
    }

    @Test public void legacyProviderTypesSurvivePortableCatalogRewrite() throws Exception {
        String apple = "https://music.apple.com/us/playlist/name/pl.one";
        String spotify = "https://open.spotify.com/playlist/ONE";
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvCatalogStore.PLAYLIST_FILE, "playlist_name,playlist_url\r\n"
                + "Apple," + apple + "\r\nSpotify," + spotify + "\r\n");
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertEquals(PlaylistType.APPLE, store.playlist(apple).type());
            assertEquals(PlaylistType.SPOTIFY, store.playlist(spotify).type());
            assertEquals(0, store.playlist(apple).lastSyncedAt());
            store.putPlaylist(store.playlist(apple).withLastSyncedAt(456).withDocument("content://library/playlist"));
        }
        List<Map<String, String>> exported = CsvCodec.read(disk.get(CsvCatalogStore.PLAYLIST_FILE));
        assertEquals(List.of("APPLE", "SPOTIFY"), exported.stream().map(row -> row.get("playlist_type")).toList());
        try (CsvCatalogStore reopened = new CsvCatalogStore(files(disk, false))) {
            assertEquals(PlaylistType.APPLE, reopened.playlist(apple).type());
            assertEquals("content://library/playlist", reopened.playlist(apple).documentUri());
            assertEquals(456, reopened.playlist(apple).lastSyncedAt());
            assertEquals(2, reopened.playlists().size());
        }
    }

    @Test public void unknownProviderValuesFallBackToTheStoredSourceUrl() {
        assertEquals(PlaylistType.AMAZON, CatalogColumns.playlist(Map.of(
                "playlist_url", "https://music.amazon.in/playlists/ONE", "playlist_type", "FUTURE")).type());
        assertEquals(PlaylistType.YOUTUBE, CatalogColumns.playlist(Map.of(
                "playlist_url", "https://music.youtube.com/playlist?list=ONE", "playlist_type", "UNKNOWN")).type());
        assertEquals(PlaylistType.UNKNOWN, CatalogColumns.playlist(Map.of("playlist_url", "invalid")).type());
    }

    @Test public void failedPlaylistDeletionRestoresSongRowsAndDoesNotAdvanceMemory() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.putPlaylist(new CatalogPlaylist("source", "Name", "", true, 1, 0));
            store.putSong(CatalogSong.pending("one", "source",
                    new RemoteTrack("ID", "Title", "Artist", "", 1, 120, "")));
        }
        CsvCatalogStore.Files failing = new CsvCatalogStore.Files() {
            @Override public String read(String name) { return disk.getOrDefault(name, ""); }
            @Override public void write(String name, String text) throws IOException {
                if (name.equals(CsvCatalogStore.PLAYLIST_FILE)) throw new IOException("Full disk");
                disk.put(name, text);
            }
        };
        try (CsvCatalogStore store = new CsvCatalogStore(failing)) {
            assertThrows(IOException.class, () -> store.deletePlaylist("source"));
            assertNotNull(store.playlist("source"));
            assertEquals(1, store.songs("source").size());
        }
        try (CsvCatalogStore reopened = new CsvCatalogStore(files(disk, false))) {
            assertNotNull(reopened.playlist("source"));
            assertEquals(1, reopened.songs("source").size());
        }
    }

    @Test public void songDeletionIsDurableAndFailedWritesKeepTheCheckpoint() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.putPlaylist(new CatalogPlaylist("source", "Name", "", true, 1, 0));
            store.putSong(CatalogSong.pending("one", "source",
                    new RemoteTrack("ID", "Title", "Artist", "", 1, 120, "")));
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, true))) {
            assertThrows(IOException.class, () -> store.deleteSong("one"));
            assertEquals(1, store.songs("source").size());
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.deleteSong("one");
        }
        try (CsvCatalogStore store = new CsvCatalogStore(files(disk, false))) {
            assertTrue(store.songs("source").isEmpty());
            assertNotNull(store.playlist("source"));
        }
    }

    @Test public void failedSnapshotReplacementRestoresPortableMembershipAndKeepsMemoryUnchanged() throws Exception {
        Map<String, String> disk = new HashMap<>();
        CatalogPlaylist original = new CatalogPlaylist("source", "Original", "", true, 1, 0);
        CatalogSong originalSong = CatalogSong.pending("one", "source",
                new RemoteTrack("ID", "Title", "Artist", "", 1, 120, ""));
        try (CatalogStore store = new CsvCatalogStore(files(disk, false))) {
            store.putPlaylist(original);
            store.putSong(originalSong);
        }
        CsvCatalogStore.Files failing = new CsvCatalogStore.Files() {
            @Override public String read(String name) { return disk.getOrDefault(name, ""); }
            @Override public void write(String name, String text) throws IOException {
                if (name.equals(CsvCatalogStore.PLAYLIST_FILE)) throw new IOException("Full disk");
                disk.put(name, text);
            }
        };
        try (CatalogStore store = new CsvCatalogStore(failing)) {
            assertThrows(IOException.class, () -> store.replacePlaylist(
                    new CatalogPlaylist("source", "Changed", "", true, 0, 0), List.of()));
            assertEquals(original, store.playlist("source"));
            assertEquals(List.of(originalSong), store.songs("source"));
        }
        try (CatalogStore reopened = new CsvCatalogStore(files(disk, false))) {
            assertEquals(original, reopened.playlist("source"));
            assertEquals(List.of(originalSong), reopened.songs("source"));
        }
    }

    @Test public void invalidReplacementAttributionCannotOverwriteAnotherPlaylistsRows() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CatalogStore store = new CsvCatalogStore(files(disk, false))) {
            var source = new CatalogPlaylist("source", "Source", "", true, 0, 0);
            store.putPlaylist(source);
            store.putPlaylist(new CatalogPlaylist("other", "Other", "", true, 1, 0));
            CatalogSong other = CatalogSong.pending("shared-key", "other",
                    new RemoteTrack("ID", "Title", "Artist", "", 1, 120, ""));
            store.putSong(other);
            assertThrows(IOException.class, () -> store.replacePlaylist(source, List.of(other)));
            assertEquals(List.of(other), store.songs("other"));
            assertTrue(store.songs("source").isEmpty());
        }
    }

    private static CsvCatalogStore.Files files(Map<String, String> content, boolean failWrites) {
        return new CsvCatalogStore.Files() {
            public String read(String name) { return content.getOrDefault(name, ""); }
            public void write(String name, String text) throws IOException {
                if (failWrites) throw new IOException("Full disk");
                content.put(name, text);
            }
        };
    }
}
