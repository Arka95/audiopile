package com.audiopile.app.importing.providers.amazon;

import com.audiopile.app.importing.RemotePlaylist;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

/** Offline DOM snapshot tests for virtualized playlist merging and completeness evidence. */
public class AmazonPlaylistImporterTest {
    private static final String URL = "https://music.amazon.in/playlists/example";

    @Test
    public void mergesVirtualSnapshotsInPositionOrderWithoutDroppingRepeatedSongs() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("3 songs", row("/albums/album?trackAsin=SONG", "Repeated", "3", ""),
                row("/songs/OTHER", "Other", "2", "")));
        collector.add(snapshot("3 songs", row("/albums/album?trackAsin=SONG", "Repeated", "1", ""),
                row("/songs/OTHER", "Other", "2", "")));

        RemotePlaylist result = collector.playlist(false);
        assertTrue(result.countVerified());
        assertEquals(3, result.tracks().size());
        assertEquals("Public playlist", result.name());
        assertEquals("SONG", result.tracks().get(0).songId());
        assertEquals("OTHER", result.tracks().get(1).songId());
        assertEquals("SONG", result.tracks().get(2).songId());
        assertEquals(225, result.tracks().get(0).durationSeconds());
        assertEquals("https://music.amazon.in/albums/album?trackAsin=SONG",
                result.tracks().get(0).songUrl());
        assertFalse(collector.playlist(true).countVerified());
    }

    @Test
    public void dataKeysRetainUnnumberedOccurrencesAndNonTrackRowsAreIgnored() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        JSONObject first = row("/tracks/ONE", "Title", "", "slot-a");
        collector.add(snapshot("2 tracks", first, row("/tracks/ONE", "Title", "", "slot-b"),
                row("/artists/ARTIST", "Not a song", "", "artist")));
        collector.add(snapshot("2 tracks", first));

        RemotePlaylist result = collector.playlist(false);
        assertTrue(result.countVerified());
        assertEquals(2, result.tracks().size());
        assertEquals(1, result.tracks().get(0).position());
        assertEquals(2, result.tracks().get(1).position());
    }

    @Test
    public void missingAndMismatchedCountsRemainUnverified() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("", row("/songs/ID", "Title", "", "")));
        assertFalse(collector.playlist(false).countVerified());
        assertEquals(-1, collector.playlist(false).expectedCount());
        collector.add(snapshot("1,234 songs"));
        assertEquals(1234, collector.playlist(false).expectedCount());
        assertFalse(collector.playlist(false).countVerified());
    }

    @Test public void retainsEachSongsArtworkWhileKeepingThePlaylistCoverAsFallback() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("2 songs",
                row("/songs/ONE", "First", "1", "").put("artwork", "https://images.example/one.jpg"),
                row("/songs/TWO", "Second", "2", ""))
                .put("artwork", "https://images.example/playlist.jpg"));
        collector.add(snapshot("2 songs", row("/songs/ONE", "First", "1", "")));
        RemotePlaylist result = collector.playlist(false);
        assertEquals("https://images.example/one.jpg", result.tracks().get(0).artworkUrl());
        assertEquals("", result.tracks().get(1).artworkUrl());
        assertEquals("https://images.example/playlist.jpg", result.tracks().get(0).playlistArtworkUrl());
        assertEquals(result.artworkUrl(), result.tracks().get(1).playlistArtworkUrl());
    }

    private static JSONObject snapshot(String total, JSONObject... rows) throws Exception {
        return new JSONObject().put("name", "Public playlist").put("total", total)
                .put("rows", new JSONArray(rows));
    }

    private static JSONObject row(String href, String title, String position, String key) throws Exception {
        return new JSONObject().put("href", href).put("title", title).put("position", position)
                .put("key", key).put("artist", "Artist").put("album", "Album").put("duration", "3:45");
    }
}
