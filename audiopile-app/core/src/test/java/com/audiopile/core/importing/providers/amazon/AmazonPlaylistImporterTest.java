package com.audiopile.core.importing.providers.amazon;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
/** Offline DOM snapshot tests for virtualized playlist merging and completeness evidence. */
public class AmazonPlaylistImporterTest {
    private static final String URL = "https://music.amazon.in/playlists/example";

    @Test
    public void mergesVirtualSnapshotsInPositionOrderWithoutDroppingRepeatedTracks() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("3 tracks", row("/albums/album?trackAsin=SONG", "Repeated", "3", ""),
                row("/tracks/OTHER", "Other", "2", "")));
        collector.add(snapshot("3 tracks", row("/albums/album?trackAsin=SONG", "Repeated", "1", ""),
                row("/tracks/OTHER", "Other", "2", "")));

        ProviderPlaylist result = collector.playlist(false);
        assertTrue(result.countVerified());
        assertEquals(3, result.tracks().size());
        assertEquals("Public playlist", result.name());
        assertEquals("SONG", result.tracks().get(0).trackId());
        assertEquals("OTHER", result.tracks().get(1).trackId());
        assertEquals("SONG", result.tracks().get(2).trackId());
        assertEquals(225, result.tracks().get(0).durationSeconds());
        assertEquals("https://music.amazon.in/albums/album?trackAsin=SONG",
                result.tracks().get(0).trackUrl());
        ProviderPlaylist capped = collector.playlist(true);
        assertFalse(capped.countVerified());
        assertEquals(3, capped.tracks().size());
    }

    @Test
    public void dataKeysRetainUnnumberedOccurrencesAndNonTrackRowsAreIgnored() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        JSONObject first = row("/tracks/ONE", "Title", "", "slot-a");
        collector.add(snapshot("2 tracks", first, row("/tracks/ONE", "Title", "", "slot-b"),
                row("/artists/ARTIST", "Not a track", "", "artist")));
        collector.add(snapshot("2 tracks", first));

        ProviderPlaylist result = collector.playlist(false);
        assertTrue(result.countVerified());
        assertEquals(2, result.tracks().size());
        assertEquals(1, result.tracks().get(0).position());
        assertEquals(2, result.tracks().get(1).position());
    }

    @Test
    public void missingAndMismatchedCountsStillReturnEveryCollectedTrackUnverified() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("", row("/tracks/ID", "Title", "", "")));
        ProviderPlaylist missing = collector.playlist(false);
        assertFalse(missing.countVerified());
        assertEquals(1, missing.tracks().size());
        collector.add(snapshot("1,234 tracks"));
        ProviderPlaylist mismatched = collector.playlist(false);
        assertFalse(mismatched.countVerified());
        assertEquals(1234, mismatched.expectedCount());
        assertEquals(1, mismatched.tracks().size());
    }

    @Test public void recognizedTracksWithoutUsableRowsFailAsPossibleFormatChange() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("2 tracks", row("/tracks/ID", "", "1", "")).put("candidateRows", 2));
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED,
                assertThrows(ImportFailure.class, () -> collector.playlist(false)).code());
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, collector.timeoutFailure().code());
    }

    @Test public void loadingAndConfirmedEmptyPlaylistsRemainDistinct() throws Exception {
        AmazonPlaylistImporter.Collector loading = new AmazonPlaylistImporter.Collector(URL);
        loading.observe(new JSONObject().put("playlistHeader", false).put("candidateRows", 0));
        assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, loading.timeoutFailure().code());
        AmazonPlaylistImporter.Collector empty = new AmazonPlaylistImporter.Collector(URL);
        empty.add(snapshot("0 tracks").put("candidateRows", 3));
        assertTrue(empty.playlist(false).countVerified());
        assertTrue(empty.playlist(false).tracks().isEmpty());
    }

    @Test public void retainsEachTracksCoverArtWhileKeepingThePlaylistCoverAsFallback() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("2 tracks",
                row("/tracks/ONE", "First", "1", "").put("coverArt", "https://images.example/one.jpg"),
                row("/tracks/TWO", "Second", "2", ""))
                .put("coverArt", "https://images.example/playlist.jpg"));
        collector.add(snapshot("2 tracks", row("/tracks/ONE", "First", "1", "")));
        ProviderPlaylist result = collector.playlist(false);
        assertEquals("https://images.example/one.jpg", result.tracks().get(0).coverArtUrl());
        assertEquals("", result.tracks().get(1).coverArtUrl());
        assertEquals("https://images.example/playlist.jpg", result.tracks().get(0).playlistCoverArtUrl());
        assertEquals(result.coverArtUrl(), result.tracks().get(1).playlistCoverArtUrl());
    }

    @Test public void amazonWordingAndLegacyPathsStillCountAsTracks() throws Exception {
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot("2 songs", row("/songs/LEGACY", "Legacy", "1", ""),
                row("/albums/album?trackAsin=NEW", "New", "2", "")));
        ProviderPlaylist result = collector.playlist(false);
        assertTrue(result.countVerified());
        assertEquals("LEGACY", result.tracks().get(0).trackId());
        assertEquals("NEW", result.tracks().get(1).trackId());
    }

    @Test public void anAudioPageBecomesATrackOnlyOnceItShowsTheRequestedAudio() throws Exception {
        String url = "https://music.amazon.in/tracks/B0FSRPD7RN";
        JSONObject page = new JSONObject().put("id", "B0FSRPD7RN").put("title", " Title ").put("artist", "One, Two")
                .put("album", "Album").put("duration", 245).put("coverArt", "https://images.example/500.jpg");
        ProviderTrack track = AmazonPlaylistImporter.audio(url, page);
        assertEquals("B0FSRPD7RN", track.trackId());
        assertEquals("Title", track.title());
        assertEquals("One, Two", track.artist());
        assertEquals("Album", track.album());
        assertEquals(245, track.durationSeconds());
        assertEquals(url, track.trackUrl());
        assertEquals("https://images.example/500.jpg", track.coverArtUrl());
        assertNull(AmazonPlaylistImporter.audio(url, new JSONObject(page.toString()).put("artist", "")));
        assertNull(AmazonPlaylistImporter.audio(url, new JSONObject(page.toString()).put("id", "B0OTHER000")));
    }

    private static JSONObject snapshot(String total, JSONObject... rows) throws Exception {
        return new JSONObject().put("name", "Public playlist").put("total", total).put("playlistHeader", true)
                .put("rows", new JSONArray(rows));
    }

    private static JSONObject row(String href, String title, String position, String key) throws Exception {
        return new JSONObject().put("href", href).put("title", title).put("position", position)
                .put("key", key).put("artist", "Artist").put("album", "Album").put("duration", "3:45");
    }
}
