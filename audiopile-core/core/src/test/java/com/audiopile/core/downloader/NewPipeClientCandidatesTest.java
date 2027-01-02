package com.audiopile.core.downloader;

import com.audiopile.core.model.AudioCandidate;
import java.util.List;
import org.junit.Test;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import static org.junit.Assert.*;

/** Offline conversion of NewPipe result rows into download candidates, as used by search, related and mix lookups. */
public class NewPipeClientCandidatesTest {
    @Test public void keepsOnlyWatchVideosWithCanonicalUrlsAndSourceAttribution() throws Exception {
        List<InfoItem> rows = List.of(
                NewPipePlaylistMetadataTest.video("abcdefghijk"),
                new StreamInfoItem(0, "https://www.youtube.com/shorts/abcdefghijk", "Short", StreamType.VIDEO_STREAM),
                new StreamInfoItem(0, "https://youtu.be/Abcdefghijk", "Short link", StreamType.VIDEO_STREAM));
        List<AudioCandidate> result = NewPipeClient.videoCandidates(rows, Integer.MAX_VALUE, () -> {});
        assertEquals(2, result.size());
        assertEquals(new AudioCandidate("https://www.youtube.com/watch?v=abcdefghijk", "Song", "Artist", 201, ""),
                result.get(0));
        assertEquals("https://www.youtube.com/watch?v=Abcdefghijk", result.get(1).url());
    }

    @Test public void stopsAtTheLimitAndToleratesMissingRows() throws Exception {
        List<InfoItem> rows = List.of(NewPipePlaylistMetadataTest.video("abcdefghijk"),
                NewPipePlaylistMetadataTest.video("bcdefghijkl"), NewPipePlaylistMetadataTest.video("cdefghijklm"));
        assertEquals(2, NewPipeClient.videoCandidates(rows, 2, () -> {}).size());
        assertTrue(NewPipeClient.videoCandidates(null, 5, () -> {}).isEmpty());
    }

    @Test public void cancellationInterruptsTheConversion() {
        List<InfoItem> rows = List.of(NewPipePlaylistMetadataTest.video("abcdefghijk"));
        assertThrows(InterruptedException.class, () -> NewPipeClient.videoCandidates(rows, 5, () -> {
            throw new InterruptedException();
        }));
    }
}
