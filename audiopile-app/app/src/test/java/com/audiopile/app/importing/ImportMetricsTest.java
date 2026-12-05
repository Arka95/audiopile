package com.audiopile.app.importing;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Stage accounting remains accurate for failures and concurrency without changing workflow outcomes. */
public class ImportMetricsTest {
    @Test public void successfulAndFailedStagesEmitLifecycleEventsAndRetainTheOriginalFailure() throws Exception {
        List<ImportMetrics.Event> events = new ArrayList<>();
        ImportMetrics metrics = new ImportMetrics("run", events::add);
        assertEquals("audio", metrics.measure("transfer", () -> "audio"));
        IOException expected = new IOException("private source detail");
        assertSame(expected, assertThrows(IOException.class,
                () -> metrics.measureIo("transfer", () -> { throw expected; })));
        assertEquals(2, metrics.snapshot().stages().get("transfer").calls());
        assertEquals(1, metrics.snapshot().stages().get("transfer").failures());
        assertEquals(List.of(true, false, true, false), events.stream().map(ImportMetrics.Event::started).toList());
        assertTrue(events.get(3).failed());
        assertFalse(events.toString().contains("private source detail"));
    }

    @Test public void brokenObserversCannotFailSuccessfulWorkOrReplaceOperationFailures() throws Exception {
        ImportMetrics metrics = new ImportMetrics("run", event -> { throw new IllegalStateException("observer"); });
        assertEquals("saved", metrics.measure("publish", () -> "saved"));
        IOException expected = new IOException("storage");
        assertSame(expected, assertThrows(IOException.class,
                () -> metrics.measureIo("publish", () -> { throw expected; })));
        assertEquals(1, metrics.snapshot().stages().get("publish").failures());
    }

    @Test(timeout = 5000) public void parallelOperationsKeepAllCountersAndSnapshotsAreIndependent() throws Exception {
        ImportMetrics metrics = new ImportMetrics("run");
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch started = new CountDownLatch(2);
        try {
            var first = executor.submit(() -> metrics.measure("transfer", () -> {
                started.countDown();
                assertTrue(started.await(2, TimeUnit.SECONDS));
                return null;
            }));
            var second = executor.submit(() -> metrics.measure("transfer", () -> {
                started.countDown();
                assertTrue(started.await(2, TimeUnit.SECONDS));
                return null;
            }));
            first.get();
            second.get();
            ImportMetrics.Snapshot snapshot = metrics.snapshot();
            metrics.measure("transfer", () -> null);
            assertEquals(2, snapshot.stages().get("transfer").calls());
            assertEquals(3, metrics.snapshot().stages().get("transfer").calls());
        } finally {
            executor.shutdownNow();
        }
    }
}
