package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;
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
