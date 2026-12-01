package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Offline YouTube/Music link and native-metadata adaptation tests; no extraction or media effects. */
public class YouTubePlaylistImporterTest {
    static final String ID = "PL5dCVHASbhlwRX3zJdl20Q5MHEpnfayEO";
    public static final String URL = "https://www.youtube.com/playlist?list=" + ID;
    public static final String MUSIC_URL = "https://music.youtube.com/playlist?list=" + ID;
    public static final String FIRST = "abcdefghijk";

    @Test public void normalizesMusicAndPlaylistContextLinksWithoutChangingIdCase() {
        for (String link : List.of(MUSIC_URL + "&si=share", URL, "https://youtube.com/playlist/?list=" + ID,
                "https://m.youtube.com/watch?v=abcdefghijk&list=" + ID,
                "https://youtu.be/abcdefghijk?list=" + ID)) {
            assertEquals(URL, YouTubeLinks.canonical(link));
        }
        for (String invalid : List.of("https://music.youtube.com", "https://music.youtube.com/",
                "https://www.youtube.com/watch?v=abcdefghijk", "https://youtu.be/abcdefghijk",
                "https://www.youtube.com/playlist?list=", URL + "&list=other", URL + "%26other",
                URL.replace("https:", "http:"), URL.replace(".com", ".com.evil.example"),
                URL.replace(".com", ".com:8443"), URL.replace("www.", "user@www."),
                "https://www.youtube.com/playlist?note=ignored%26list%3D" + ID)) {
            assertThrows(invalid, IllegalArgumentException.class, () -> YouTubeLinks.canonical(invalid));
        }
    }

    @Test public void preservesOccurrencesAttributionAndCaseDistinctPortableVideoIds() throws Exception {
        RemotePlaylist result = importer(page(3, video(FIRST), video("Abcdefghijk"), video(FIRST)))
                .importPlaylist(new Playlist(MUSIC_URL), () -> {});
        assertEquals(URL, result.url());
        assertEquals(PlaylistType.YOUTUBE, result.source().type());
        assertEquals(3, result.tracks().size());
        assertTrue(result.countVerified());
        RemoteTrack first = result.tracks().get(0);
        assertEquals("youtube:6162636465666768696a6b", first.songId());
        assertNotEquals(first.identity(), result.tracks().get(1).identity());
        assertEquals(first.identity(), result.tracks().get(2).identity());
        assertEquals("https://www.youtube.com/watch?v=Abcdefghijk", result.tracks().get(1).songUrl());
        assertEquals("Song", first.title());
        assertEquals("Artist, Guest", first.artist());
        assertEquals("Album", first.album());
        assertEquals(201, first.durationSeconds());
        assertEquals(List.of(1, 2, 3), result.tracks().stream().map(RemoteTrack::position).toList());
    }

    @Test public void unavailableAndMalformedEntriesRetainPartialCountAndAvailableOrder() throws Exception {
        RemotePlaylist result = importer(page(8, video(FIRST), "null",
                "{\"id\":\"ABCDEFGHIJK\",\"title\":\"Hidden\",\"availability\":\"private\"}",
                "{\"id\":\"12345678901\",\"title\":\"[Deleted video]\"}",
                "{\"id\":\"invalid\",\"title\":\"Malformed\"}",
                "{\"id\":\"12345678901\",\"title\":\"Other\",\"uploader\":\"Channel\"}"))
                .importPlaylist(new Playlist(URL), () -> {});
        assertEquals(2, result.tracks().size());
        assertEquals(8, result.expectedCount());
        assertFalse(result.countVerified());
        assertEquals(List.of(1, 6), result.tracks().stream().map(RemoteTrack::position).toList());
        assertEquals("Channel", result.tracks().get(1).artist());
        assertEquals(-1, result.tracks().get(1).durationSeconds());
    }

    @Test public void extractedEntryCountAloneDoesNotClaimSourceCompleteness() throws Exception {
        JSONObject metadata = new JSONObject(page(1, video(FIRST)));
        metadata.remove("playlist_count");
        metadata.put("n_entries", 1);
        RemotePlaylist result = importer(metadata.toString()).importPlaylist(new Playlist(URL), () -> {});
        assertEquals(1, result.tracks().size());
        assertEquals(-1, result.expectedCount());
        assertFalse(result.countVerified());
    }

    @Test public void mismatchedOrIncompleteMetadataFailsBeforeReturningTracks() throws Exception {
        String valid = page(1, video(FIRST));
        for (String invalid : List.of("invalid JSON", valid.replace(ID, "PLother"),
                valid.replace("\"title\":\"Test playlist\"", "\"title\":\"\""),
                "{\"_type\":\"playlist\",\"id\":\"" + ID + "\",\"title\":\"Test playlist\"}",
                page(0, video(FIRST)))) {
            ImportFailure failure = assertThrows(ImportFailure.class,
                    () -> importer(invalid).importPlaylist(new Playlist(URL), () -> {}));
            assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, failure.code());
        }
    }

    @Test public void cancellationBeforeAndDuringMetadataReadingPropagates() {
        AtomicInteger reads = new AtomicInteger();
        AtomicBoolean stopped = new AtomicBoolean(true);
        YouTubePlaylistImporter importer = new YouTubePlaylistImporter((url, stop) -> {
            assertEquals(URL, url);
            reads.incrementAndGet();
            stopped.set(true);
            return page(1, video(FIRST));
        });
        SongRetryHandler.Cancellation cancellation = () -> {
            if (stopped.get()) throw new InterruptedException();
        };
        assertThrows(InterruptedException.class,
                () -> importer.importPlaylist(new Playlist(MUSIC_URL), cancellation));
        assertEquals(0, reads.get());
        stopped.set(false);
        assertThrows(InterruptedException.class,
                () -> importer.importPlaylist(new Playlist(MUSIC_URL), cancellation));
        assertEquals(1, reads.get());
    }

    public static String page(int total, String... entries) {
        return "{\"_type\":\"playlist\",\"id\":\"" + ID + "\",\"title\":\"Test playlist\","
                + "\"playlist_count\":" + total + ",\"entries\":[" + String.join(",", entries) + "]}";
    }

    public static String video(String id) {
        return "{\"id\":\"" + id + "\",\"title\":\"Song\",\"artists\":[\"Artist\",\"Guest\"],"
                + "\"album\":\"Album\",\"duration\":201.9}";
    }

    private static YouTubePlaylistImporter importer(String json) {
        return new YouTubePlaylistImporter((url, stop) -> json);
    }
}
