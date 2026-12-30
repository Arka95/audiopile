package com.audiopile.core.importing.providers.youtube;

import com.audiopile.core.importing.Cancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import static org.junit.Assert.*;
/** Offline link validation and typed NewPipe metadata adaptation, without SDK/network execution. */
public class YouTubePlaylistImporterTest {
    static final String ID = "PL5dCVHASbhlwRX3zJdl20Q5MHEpnfayEO";
    public static final String URL = "https://www.youtube.com/playlist?list=" + ID;
    public static final String MUSIC_URL = "https://music.youtube.com/playlist?list=" + ID;
    public static final String FIRST = "abcdefghijk";

    @Test public void normalizesMusicAndPlaylistContextLinksWithoutChangingIdCase() {
        for (String link : List.of(MUSIC_URL + "&si=share", URL, "https://youtube.com/playlist/?list=" + ID,
                "https://m.youtube.com/watch?v=abcdefghijk&list=" + ID, "https://youtu.be/abcdefghijk?list=" + ID)) {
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
        ProviderPlaylist result = new YouTubePlaylistImporter((p, stop) ->
                page(p, 3, video(FIRST), video("Abcdefghijk"), video(FIRST)))
                .importPlaylist(new PlaylistLink(MUSIC_URL), () -> {});
        assertEquals(URL, result.url());
        assertEquals(3, result.tracks().size());
        assertTrue(result.countVerified());
        var first = result.tracks().get(0);
        assertEquals("youtube:6162636465666768696a6b", first.trackId());
        assertNotEquals(first.identity(), result.tracks().get(1).identity());
        assertEquals(first.identity(), result.tracks().get(2).identity());
        assertEquals("https://www.youtube.com/watch?v=Abcdefghijk", result.tracks().get(1).trackUrl());
        assertEquals("Song", first.title());
        assertEquals("Artist", first.artist());
        assertEquals("", first.album());
        assertEquals(201, first.durationSeconds());
        assertEquals(List.of(1, 2, 3), result.tracks().stream().map(t -> t.position()).toList());
    }

    @Test public void unavailableEntriesAndIncompletePagesRetainSourceCountAndOrder() throws Exception {
        StreamInfoItem deleted = new StreamInfoItem(0, "https://www.youtube.com/watch?v=12345678901",
                "[Deleted video]", StreamType.VIDEO_STREAM);
        ProviderPlaylist result = page(new PlaylistLink(URL), 8, video(FIRST), null, deleted, video("invalid"), video(FIRST));
        assertEquals(2, result.tracks().size());
        assertEquals(8, result.expectedCount());
        assertFalse(result.countVerified());
        assertEquals(List.of(1, 5), result.tracks().stream().map(t -> t.position()).toList());
        assertFalse(NewPipePlaylistMetadata.adapt(new PlaylistLink(URL), "Title", 1, List.of(video(FIRST)), false).countVerified());
        assertFalse(page(new PlaylistLink(URL), -1, video(FIRST)).countVerified());
    }

    @Test public void malformedCountsAndBlankNamesFail() {
        assertThrows(ImportFailure.class, () -> page(new PlaylistLink(URL), 0, video(FIRST)));
        assertThrows(ImportFailure.class, () -> NewPipePlaylistMetadata.adapt(
                new PlaylistLink(URL), "", 1, List.of(video(FIRST)), true));
    }

    @Test public void unreadableTrackPagesFailOnlyWithStructuralParsingEvidence() throws Exception {
        ParsingException broken = new ParsingException("Unexpected track data");
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> NewPipeClient.requireReadableTracks(2, List.of(), List.of(broken))).code());
        NewPipeClient.requireReadableTracks(0, List.of(), List.of(broken));
        NewPipeClient.requireReadableTracks(2, List.of(video(FIRST)), List.of(broken));
        NewPipeClient.requireReadableTracks(2, List.of(), List.of(new ContentNotAvailableException("Private")));
    }

    @Test public void cancellationBeforeAndDuringMetadataReadingPropagates() {
        AtomicInteger reads = new AtomicInteger();
        AtomicBoolean stopped = new AtomicBoolean(true);
        var importer = new YouTubePlaylistImporter((playlist, stop) -> {
            assertEquals(URL, playlist.url());
            reads.incrementAndGet();
            stopped.set(true);
            return page(playlist, 1, video(FIRST));
        });
        Cancellation cancellation = () -> { if (stopped.get()) throw new InterruptedException(); };
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(MUSIC_URL), cancellation));
        assertEquals(0, reads.get());
        stopped.set(false);
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(MUSIC_URL), cancellation));
        assertEquals(1, reads.get());
    }

    public static ProviderPlaylist page(PlaylistLink playlist, int count, StreamInfoItem... entries) throws ImportFailure {
        return NewPipePlaylistMetadata.adapt(playlist, "Test playlist", count, Arrays.asList(entries), true);
    }

    public static StreamInfoItem video(String id) {
        var item = new StreamInfoItem(0, "https://www.youtube.com/watch?v=" + id, "Song", StreamType.VIDEO_STREAM);
        item.setUploaderName("Artist");
        item.setDuration(201);
        return item;
    }
}
