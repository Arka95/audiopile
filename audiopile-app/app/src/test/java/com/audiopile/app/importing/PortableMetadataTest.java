package com.audiopile.app.importing;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** Cross-platform metadata signatures and the app download retry policy, without real media or network. */
public class PortableMetadataTest {
    @Test public void invalidExtractorOptionsStopWithoutBlindRetries() throws Exception {
        java.util.ArrayList<Integer> attempts = new java.util.ArrayList<>();
        SongRetryHandler.Outcome<String> outcome = new SongRetryHandler(delay -> {}).run(0,
                () -> { throw new Exception("yt-dlp: error: no such option: --unsupported-option"); },
                attempts::add, (strategy, failure) -> true, () -> {});
        assertEquals(ImportFailure.Code.INVALID_INPUT, outcome.failure().code());
        assertEquals(List.of(1), attempts);
    }

    @Test public void metadataSignatureMatchesPythonJsonGoldenValue() {
        assertEquals("264475112e4c", ImportIds.metadataSignature(
                new RemoteTrack("AMAZON1", "Caf\u00e9 \u266b", "Artist", "Album", 1, 120, "")));
        assertTrue(new RemoteTrack("ID", " Title ", " Artist ", "", 1, -1, "").matches(
                new RemoteTrack("", "title", "artist", "", 0, -1, "")));
        assertFalse(new RemoteTrack("OTHER", "Title", "Artist", "", 1, -1, "").matches(
                new RemoteTrack("ID", "Title", "Artist", "", 0, -1, "")));
    }

    @Test public void retryPolicyBackoffIsBoundedAndCancellationPropagates() throws Exception {
        java.util.ArrayList<Long> waits = new java.util.ArrayList<>();
        java.util.ArrayList<Integer> attempts = new java.util.ArrayList<>();
        SongRetryHandler.Outcome<String> outcome = new SongRetryHandler(waits::add).run(0,
                () -> { throw new java.net.SocketTimeoutException(); }, attempts::add,
                (strategy, failure) -> true, () -> {});
        assertEquals(List.of(1, 2, 3), attempts);
        assertEquals(List.of(500L, 1000L), waits);
        assertEquals(ImportFailure.Code.TRANSIENT, outcome.failure().code());
        assertThrows(InterruptedException.class, () -> new SongRetryHandler().run(0,
                () -> { throw new InterruptedException(); }, ignored -> {}, (strategy, failure) -> true, () -> {}));
    }
}
