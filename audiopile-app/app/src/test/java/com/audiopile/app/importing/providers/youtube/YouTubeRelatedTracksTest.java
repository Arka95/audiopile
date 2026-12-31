package com.audiopile.app.importing.providers.youtube;

import static org.junit.Assert.*;

import com.audiopile.core.model.AudioCandidate;
import com.audiopile.app.recommendations.OnlineTrack;

import org.junit.Test;

import java.io.IOException;
import java.util.List;

/** Verifies the actual provider adapter's related/radio failure contract without network requests. */
public class YouTubeRelatedTracksTest {
    private static final String URL = "https://www.youtube.com/watch?v=AAAAAAAAAAA";
    private static final OnlineTrack TRACK = new OnlineTrack(URL, "Song", "Artist", 200);

    private static class Metadata implements YouTubeRelatedTracks.IMetadata {
        boolean relatedFails;
        boolean mixFails;
        String requestedMix;
        List<OnlineTrack> related = List.of();

        public List<AudioCandidate> search(String query) {
            return List.of(new AudioCandidate(URL, "Seed", "Artist", 200, ""));
        }
        public List<OnlineTrack> related(String url) throws Exception {
            if (relatedFails) throw new IOException("related unavailable");
            return related;
        }
        public List<OnlineTrack> mix(String url) throws Exception {
            requestedMix = url;
            if (mixFails) throw new IOException("mix unavailable");
            return List.of(TRACK);
        }
    }

    @Test public void radioFallbackWorksEvenWhenStreamMetadataFails() throws Exception {
        Metadata metadata = new Metadata();
        metadata.relatedFails = true;
        assertEquals(List.of(TRACK), new YouTubeRelatedTracks(metadata).related("Artist Seed"));
        assertEquals(URL + "&list=RDAAAAAAAAAAA", metadata.requestedMix);
    }

    @Test public void bothFailuresPropagateButPartialRelatedTracksSurvive() throws Exception {
        Metadata metadata = new Metadata();
        metadata.relatedFails = true;
        metadata.mixFails = true;
        assertThrows(IOException.class, () -> new YouTubeRelatedTracks(metadata).related("query"));
        metadata.relatedFails = false;
        metadata.related = List.of(TRACK);
        assertEquals(List.of(TRACK), new YouTubeRelatedTracks(metadata).related("query"));
    }

    @Test public void enoughRelatedTracksAvoidTheRadioRequest() throws Exception {
        Metadata metadata = new Metadata();
        metadata.related = java.util.Collections.nCopies(10, TRACK);
        assertEquals(10, new YouTubeRelatedTracks(metadata).related("query").size());
        assertNull(metadata.requestedMix);
    }

    @Test public void interruptionDoesNotBecomeAnEmptySuccessfulResult() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, () -> new YouTubeRelatedTracks(new Metadata()).related("query"));
        } finally {
            Thread.interrupted();
        }
    }
}
