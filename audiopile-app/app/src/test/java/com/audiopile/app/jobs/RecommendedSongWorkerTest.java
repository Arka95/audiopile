package com.audiopile.app.jobs;

import static org.junit.Assert.*;

import com.audiopile.app.data.storage.StorageException;
import com.audiopile.core.importing.ImportFailure;

import org.junit.Test;

/** Covers the durable add job's retry budget without scheduling Android or contacting a provider. */
public class RecommendedSongWorkerTest {
    @Test public void retriesTransientTransportFailuresExactlyTwice() {
        Exception offline = new java.net.UnknownHostException("offline");
        assertTrue(RecommendedSongWorker.shouldRetry(offline, 0));
        assertTrue(RecommendedSongWorker.shouldRetry(new Exception(offline), 1));
        assertFalse(RecommendedSongWorker.shouldRetry(offline, 2));
        assertTrue(RecommendedSongWorker.shouldRetry(new java.net.SocketTimeoutException(), 0));
        assertTrue(RecommendedSongWorker.shouldRetry(
                new ImportFailure(ImportFailure.Code.RATE_LIMITED, 429, "Rate limited"), 0));
    }

    @Test public void doesNotRetryInvalidSourcesStorageOrCancellation() {
        assertFalse(RecommendedSongWorker.shouldRetry(new StorageException("Deleted destination"), 0));
        assertFalse(RecommendedSongWorker.shouldRetry(new IllegalArgumentException("Invalid source"), 0));
        assertFalse(RecommendedSongWorker.shouldRetry(new InterruptedException(), 0));
        assertFalse(RecommendedSongWorker.shouldRetry(
                new ImportFailure(ImportFailure.Code.ACCESS_DENIED, 403, "Denied"), 0));
    }
}
