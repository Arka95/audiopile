package com.audiopile.app.importing.providers.youtube;

import static org.junit.Assert.*;

import com.audiopile.app.importing.AudioCandidate;
import com.audiopile.app.recommendations.OnlineSong;

import org.junit.Test;

import java.io.IOException;
import java.util.List;

/** Verifies the actual provider adapter's related/radio failure contract without network requests. */
public class YouTubeRelatedSongsTest {
    private static final String URL = "https://www.youtube.com/watch?v=AAAAAAAAAAA";
    private static final OnlineSong SONG = new OnlineSong(URL, "Song", "Artist", 200);

    private static class Metadata implements YouTubeRelatedSongs.Metadata {
        boolean relatedFails;
        boolean mixFails;
        String requestedMix;
        List<OnlineSong> related = List.of();

        public List<AudioCandidate> search(String query) {
            return List.of(new AudioCandidate(URL, "Seed", "Artist", 200, ""));
        }
        public List<OnlineSong> related(String url) throws Exception {
            if (relatedFails) throw new IOException("related unavailable");
            return related;
        }
        public List<OnlineSong> mix(String url) throws Exception {
            requestedMix = url;
            if (mixFails) throw new IOException("mix unavailable");
            return List.of(SONG);
        }
    }

    @Test public void radioFallbackWorksEvenWhenStreamMetadataFails() throws Exception {
        Metadata metadata = new Metadata();
        metadata.relatedFails = true;
        assertEquals(List.of(SONG), new YouTubeRelatedSongs(metadata).related("Artist Seed"));
        assertEquals(URL + "&list=RDAAAAAAAAAAA", metadata.requestedMix);
    }

    @Test public void bothFailuresPropagateButPartialRelatedSongsSurvive() throws Exception {
        Metadata metadata = new Metadata();
        metadata.relatedFails = true;
        metadata.mixFails = true;
        assertThrows(IOException.class, () -> new YouTubeRelatedSongs(metadata).related("query"));
        metadata.relatedFails = false;
        metadata.related = List.of(SONG);
        assertEquals(List.of(SONG), new YouTubeRelatedSongs(metadata).related("query"));
    }

    @Test public void enoughRelatedSongsAvoidTheRadioRequest() throws Exception {
        Metadata metadata = new Metadata();
        metadata.related = java.util.Collections.nCopies(10, SONG);
        assertEquals(10, new YouTubeRelatedSongs(metadata).related("query").size());
        assertNull(metadata.requestedMix);
    }

    @Test public void interruptionDoesNotBecomeAnEmptySuccessfulResult() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> new YouTubeRelatedSongs(new Metadata()).related("query"));
        } finally {
            Thread.interrupted();
        }
    }
}
