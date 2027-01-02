package com.audiopile.core.store;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.*;
import org.junit.Test;

import static org.junit.Assert.*;
/** Portable CSV contract: quoting, legacy rows, checkpoint recovery and failed writes. */
public class CsvPlaylistStoreTest {
    @Test public void quotedMultilineAndUnicodeFieldsRoundTrip() throws Exception {
        List<String> columns = List.of("song_title", "artist_name");
        Map<String, String> row = Map.of("song_title", "A \"track\",\nPart 2", "artist_name", "Beyonc\u00e9");
        assertEquals(List.of(row), CsvCodec.read(CsvCodec.write(columns, List.of(row)), columns));
        assertThrows(IOException.class, () -> CsvCodec.read("song_title,artist_name\r\n\"unfinished,artist"));
        assertThrows(IOException.class, () -> CsvCodec.read("song_title,song_title\r\none,two"));
    }

    @Test public void invalidCsvIsReportedAsInvalidStoreNotAsAnUnreadableFile() {
        ITextFiles files = new ITextFiles() {
            @Override public String read(String name) {
                return name.equals(CsvPlaylistStore.TRACK_FILE) ? "song_title,playlist_url\r\n\"unfinished" : "";
            }
            @Override public void write(String name, String text) {}
        };
        assertThrows(InvalidStoreException.class, () -> new CsvPlaylistStore(files));
    }

    @Test public void readsLegacyAttributionAndRetainsRepeatedOccurrences() throws Exception {
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvPlaylistStore.TRACK_FILE,
                "song_id,song_title,artist_name,playlist_url,playlist_name,playlist_position,duration\r\n"
                + "ID,Title,Artist,https://music.amazon.in/playlists/X,Name,1,03:20\r\n"
                + "ID,Title,Artist,https://music.amazon.in/playlists/X,Name,2,03:20\r\n");
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(1, store.playlists().size());
            List<StoredTrack> tracks = store.tracks("https://music.amazon.in/playlists/X");
            assertEquals(2, tracks.size());
            assertNotEquals(tracks.get(0).key(), tracks.get(1).key());
            assertEquals(200, tracks.get(0).track().durationSeconds());
            store.putTrack(tracks.get(0).completed("video", "../Music/track.mp3"));
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals("../Music/track.mp3", store.downloaded(
                    new ProviderTrack("ID", "Renamed", "", "", 0, -1, "")).localPath());
        }
    }

    @Test public void appleAttributionUsesTheSamePortableStoreWithoutChangingAmazonIds() throws Exception {
        Map<String, String> disk = new HashMap<>();
        String url = "https://music.apple.com/us/playlist/example/pl.example";
        ProviderTrack track = new ProviderTrack("apple:123", "Title", "Artist", "Album", 1, 200,
                "https://music.apple.com/us/track/title/123");
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.putPlaylist(new StoredPlaylist(url, "Apple playlist", true, 1, 0));
            store.putTrack(StoredTrack.pending("apple-key", url, track)
                    .completed("https://www.youtube.com/watch?v=abcdefghijk", "../Music/track.mp3"));
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(track, store.tracks(url).get(0).track());
            assertNotNull(store.downloaded(track));
            assertNull(store.downloaded(new ProviderTrack("123", "Title", "Artist", "Album", 1, 200, "")));
        }
    }

    @Test public void tracksByPlaylistMatchesReadingEachPlaylist() throws Exception {
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(new HashMap<>(), false))) {
            for (String url : List.of("https://open.spotify.com/playlist/ONE", "https://open.spotify.com/playlist/TWO")) {
                store.putPlaylist(new StoredPlaylist(url, url.substring(url.length() - 3), true, 2, 0));
                for (int position : new int[]{2, 1}) {
                    store.putTrack(StoredTrack.pending(url + position, url, new ProviderTrack(
                            "spotify:" + position, "Title " + position, "Artist", "", position, 100, "")));
                }
            }
            Map<String, List<StoredTrack>> grouped = store.tracksByPlaylist();
            assertEquals(2, grouped.size());
            for (StoredPlaylist playlist : store.playlists()) {
                assertEquals(store.tracks(playlist.url()), grouped.get(playlist.url()));
            }
        }
    }

    @Test public void olderFilesDefaultTheLocalPlaylistToTheRemoteNameAndAChangedOneIsSaved() throws Exception {
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvPlaylistStore.PLAYLIST_FILE, "playlist_name,playlist_url,document_uri\r\n"
                + "Gym,one,content://gym\r\nRoad trip,two,\r\n");
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals("Gym", store.playlist("one").localPlaylist());
            store.putPlaylists(List.of(store.playlist("one").withLocalPlaylist("Chill")));
        }
        assertFalse(disk.get(CsvPlaylistStore.PLAYLIST_FILE).contains("document_uri"));
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals("Gym", store.playlist("one").name());
            assertEquals("Chill", store.playlist("one").localPlaylist());
            assertEquals("Road trip", store.playlist("two").localPlaylist());
        }
    }

    @Test public void aRemoteRenameKeepsTheLocalPlaylist() {
        StoredPlaylist playlist = new StoredPlaylist("one", "Gym", true, 1, 0);
        assertEquals("Gym", playlist.withRemote("Gym 2", true, 1, 0).localPlaylist());
    }

    @Test public void failedWriteDoesNotAdvanceInMemoryCheckpoint() throws Exception {
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(new HashMap<>(), true))) {
            assertThrows(IOException.class, () -> store.putPlaylist(
                    new StoredPlaylist("url", "Name", false, -1, 0)));
            assertTrue(store.playlists().isEmpty());
        }
    }

    @Test public void providerDetailsRoundTripWithoutChangingIdentityOrDownloadCheckpoints() throws Exception {
        Map<String, String> disk = new HashMap<>();
        String url = "https://music.amazon.in/playlists/X";
        ProviderTrack original = new ProviderTrack("ID", "Title", "Artist", "Album", 2, 200, "");
        ProviderTrack decorated = original.withCoverArt("https://images.example/track.jpg",
                "https://images.example/playlist.jpg").withDetails("Album", "Various Artists", "Rock");
        StoredTrack saved = StoredTrack.pending("key", url, original).beginAttempt("run")
                .completed("video", "../Music/original.m4a").markPublished().withProviderDetails(decorated);
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.putPlaylist(new StoredPlaylist(url, "Playlist", true, 1, 0));
            store.putTrack(saved);
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(saved, store.tracks(url).get(0));
            assertEquals(original.identity(), decorated.identity());
            assertEquals(StableIds.metadataSignature(original),
                    StableIds.metadataSignature(decorated));
            assertEquals(saved, store.downloaded(original));
        }
    }

    @Test public void legacyProviderTypesSurvivePortableStoreRewrite() throws Exception {
        String apple = "https://music.apple.com/us/playlist/name/pl.one";
        String spotify = "https://open.spotify.com/playlist/ONE";
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvPlaylistStore.PLAYLIST_FILE, "playlist_name,playlist_url\r\n"
                + "Apple," + apple + "\r\nSpotify," + spotify + "\r\n");
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(Provider.APPLE, store.playlist(apple).type());
            assertEquals(Provider.SPOTIFY, store.playlist(spotify).type());
            assertEquals(0, store.playlist(apple).lastSyncedAt());
            store.putPlaylist(store.playlist(apple).withLastSyncedAt(456));
        }
        List<Map<String, String>> exported = CsvCodec.read(disk.get(CsvPlaylistStore.PLAYLIST_FILE));
        assertEquals(List.of("APPLE", "SPOTIFY"), exported.stream().map(row -> row.get("playlist_type")).toList());
        try (CsvPlaylistStore reopened = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(Provider.APPLE, reopened.playlist(apple).type());
            assertEquals(456, reopened.playlist(apple).lastSyncedAt());
            assertEquals(2, reopened.playlists().size());
        }
    }

    @Test public void unknownProviderValuesFallBackToTheStoredSourceUrl() {
        assertEquals(Provider.AMAZON, StoreColumns.playlist(Map.of(
                "playlist_url", "https://music.amazon.in/playlists/ONE", "playlist_type", "FUTURE")).type());
        assertEquals(Provider.YOUTUBE, StoreColumns.playlist(Map.of(
                "playlist_url", "https://music.youtube.com/playlist?list=ONE", "playlist_type", "UNKNOWN")).type());
        assertEquals(Provider.UNKNOWN, StoreColumns.playlist(Map.of("playlist_url", "invalid")).type());
    }

    @Test public void failedPlaylistDeletionRestoresTrackRowsAndDoesNotAdvanceMemory() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.putPlaylist(new StoredPlaylist("source", "Name", true, 1, 0));
            store.putTrack(StoredTrack.pending("one", "source",
                    new ProviderTrack("ID", "Title", "Artist", "", 1, 120, "")));
        }
        ITextFiles failing = new ITextFiles() {
            @Override public String read(String name) { return disk.getOrDefault(name, ""); }
            @Override public void write(String name, String text) throws IOException {
                if (name.equals(CsvPlaylistStore.PLAYLIST_FILE)) throw new IOException("Full disk");
                disk.put(name, text);
            }
        };
        try (CsvPlaylistStore store = new CsvPlaylistStore(failing)) {
            assertThrows(IOException.class, () -> store.deletePlaylist("source"));
            assertNotNull(store.playlist("source"));
            assertEquals(1, store.tracks("source").size());
        }
        try (CsvPlaylistStore reopened = new CsvPlaylistStore(files(disk, false))) {
            assertNotNull(reopened.playlist("source"));
            assertEquals(1, reopened.tracks("source").size());
        }
    }

    @Test public void trackDeletionIsDurableAndFailedWritesKeepTheCheckpoint() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.putPlaylist(new StoredPlaylist("source", "Name", true, 1, 0));
            store.putTrack(StoredTrack.pending("one", "source",
                    new ProviderTrack("ID", "Title", "Artist", "", 1, 120, "")));
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, true))) {
            assertThrows(IOException.class, () -> store.deleteTrack("one"));
            assertEquals(1, store.tracks("source").size());
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.deleteTrack("one");
        }
        try (CsvPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            assertTrue(store.tracks("source").isEmpty());
            assertNotNull(store.playlist("source"));
        }
    }

    @Test public void failedSnapshotReplacementRestoresPortableMembershipAndKeepsMemoryUnchanged() throws Exception {
        Map<String, String> disk = new HashMap<>();
        StoredPlaylist original = new StoredPlaylist("source", "Original", true, 1, 0);
        StoredTrack originalTrack = StoredTrack.pending("one", "source",
                new ProviderTrack("ID", "Title", "Artist", "", 1, 120, ""));
        try (IPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            store.putPlaylist(original);
            store.putTrack(originalTrack);
        }
        ITextFiles failing = new ITextFiles() {
            @Override public String read(String name) { return disk.getOrDefault(name, ""); }
            @Override public void write(String name, String text) throws IOException {
                if (name.equals(CsvPlaylistStore.PLAYLIST_FILE)) throw new IOException("Full disk");
                disk.put(name, text);
            }
        };
        try (IPlaylistStore store = new CsvPlaylistStore(failing)) {
            assertThrows(IOException.class, () -> store.replacePlaylist(
                    new StoredPlaylist("source", "Changed", true, 0, 0), List.of()));
            assertEquals(original, store.playlist("source"));
            assertEquals(List.of(originalTrack), store.tracks("source"));
        }
        try (IPlaylistStore reopened = new CsvPlaylistStore(files(disk, false))) {
            assertEquals(original, reopened.playlist("source"));
            assertEquals(List.of(originalTrack), reopened.tracks("source"));
        }
    }

    @Test public void invalidReplacementAttributionCannotOverwriteAnotherPlaylistsRows() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (IPlaylistStore store = new CsvPlaylistStore(files(disk, false))) {
            var source = new StoredPlaylist("source", "Source", true, 0, 0);
            store.putPlaylist(source);
            store.putPlaylist(new StoredPlaylist("other", "Other", true, 1, 0));
            StoredTrack other = StoredTrack.pending("shared-key", "other",
                    new ProviderTrack("ID", "Title", "Artist", "", 1, 120, ""));
            store.putTrack(other);
            assertThrows(IOException.class, () -> store.replacePlaylist(source, List.of(other)));
            assertEquals(List.of(other), store.tracks("other"));
            assertTrue(store.tracks("source").isEmpty());
        }
    }

    @Test public void putTracksWritesTheTracksFileOnceAndRejectsABatchWithAnUnknownPlaylist() throws Exception {
        Map<String, String> disk = new HashMap<>();
        int[] trackFileWrites = {0};
        ITextFiles counting = new ITextFiles() {
            public String read(String name) { return disk.getOrDefault(name, ""); }
            public void write(String name, String text) {
                if (name.equals(CsvPlaylistStore.TRACK_FILE)) trackFileWrites[0]++;
                disk.put(name, text);
            }
        };
        try (CsvPlaylistStore store = new CsvPlaylistStore(counting)) {
            store.putPlaylist(new StoredPlaylist("source", "Name", true, 1, 0));
            StoredTrack first = StoredTrack.pending("one", "source", new ProviderTrack("1", "One", "Artist", "", 1, 120, ""));
            StoredTrack second = StoredTrack.pending("two", "source", new ProviderTrack("2", "Two", "Artist", "", 2, 120, ""));
            store.putTracks(List.of(first, second));
            assertEquals(1, trackFileWrites[0]);
            assertEquals(List.of(first, second), store.tracks("source"));

            StoredTrack orphan = StoredTrack.pending("three", "missing", new ProviderTrack("3", "Three", "Artist", "", 3, 120, ""));
            assertThrows(IOException.class, () -> store.putTracks(List.of(first.completed("v", "../Music/1.mp3"), orphan)));
            assertEquals(1, trackFileWrites[0]);
            assertEquals(List.of(first, second), store.tracks("source"));
        }
    }

    private static ITextFiles files(Map<String, String> content, boolean failWrites) {
        return new ITextFiles() {
            public String read(String name) { return content.getOrDefault(name, ""); }
            public void write(String name, String text) throws IOException {
                if (failWrites) throw new IOException("Full disk");
                content.put(name, text);
            }
        };
    }
}
