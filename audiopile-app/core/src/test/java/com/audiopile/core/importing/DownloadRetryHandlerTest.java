package com.audiopile.core.importing;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.*;

/** The attempt budget, backoff delays and stop rules of the download retry policy. */
public class DownloadRetryHandlerTest {
    @Test public void invalidExtractorOptionsStopWithoutBlindRetries() throws Exception {
        List<Integer> attempts = new ArrayList<>();
        DownloadRetryHandler.Outcome<String> outcome = new DownloadRetryHandler(delay -> {}).run(0,
                () -> { throw new Exception("yt-dlp: error: no such option: --unsupported-option"); },
                attempts::add, (strategy, failure) -> true, () -> {});
        assertEquals(ImportFailure.Code.INVALID_INPUT, outcome.failure().code());
        assertEquals(List.of(1), attempts);
    }

    @Test public void backoffIsBoundedAndCancellationPropagates() throws Exception {
        List<Long> waits = new ArrayList<>();
        List<Integer> attempts = new ArrayList<>();
        DownloadRetryHandler.Outcome<String> outcome = new DownloadRetryHandler(waits::add).run(0,
                () -> { throw new SocketTimeoutException(); }, attempts::add,
                (strategy, failure) -> true, () -> {});
        assertEquals(List.of(1, 2, 3), attempts);
        assertEquals(List.of(500L, 1000L), waits);
        assertEquals(ImportFailure.Code.TRANSIENT, outcome.failure().code());
        assertThrows(InterruptedException.class, () -> new DownloadRetryHandler().run(0,
                () -> { throw new InterruptedException(); }, ignored -> {}, (strategy, failure) -> true, () -> {}));
    }
}
