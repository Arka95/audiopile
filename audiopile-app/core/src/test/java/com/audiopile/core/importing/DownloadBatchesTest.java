package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.*;
/** Exercises bounded batches and cancellation using coordinated fake work, without native processes. */
public class DownloadBatchesTest {
    @Test(timeout = 5000) public void capsConcurrencyAtTenAndRefillsBeforeSlowTaskFinishes() throws Exception {
        verifyBatches(100, 10);
    }

    @Test(timeout = 5000) public void honorsConfiguredSmallerBatches() throws Exception {
        verifyBatches(2, 2);
    }

    @Test(timeout = 5000) public void cancellationJoinsInFlightTasksBeforeReturning() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger cancelled = new AtomicInteger();
        assertThrows(InterruptedException.class, () -> DownloadBatches.run(List.of(0, 1, 2), 2, item -> {
            active.incrementAndGet();
            started.countDown();
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
                if (item == 0) throw new InterruptedException();
                release.await();
            } finally {
                active.decrementAndGet();
            }

        }, () -> {}, () -> { cancelled.incrementAndGet(); release.countDown(); }));
        assertEquals(1, cancelled.get());
        assertEquals(0, active.get());
        assertEquals(0, started.getCount());
    }

    @Test(timeout = 5000) public void stopRequestEndsWorkThatIsBlockedInEveryTask() {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch disconnected = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        assertThrows(InterruptedException.class, () -> DownloadBatches.run(List.of(0, 1, 2), 2, item -> {
            started.countDown();
            boolean interrupted = false;
            // Like a socket read, this ends when its connection is closed and ignores interruption.
            while (disconnected.getCount() > 0) {
                try { disconnected.await(); } catch (InterruptedException ignored) { interrupted = true; }
            }
            finished.incrementAndGet();
            if (interrupted) Thread.currentThread().interrupt();
        }, () -> { if (started.getCount() == 0) throw new InterruptedException(); }, disconnected::countDown));
        assertEquals(2, finished.get());
    }

    @Test public void cancellationFailureIsSuppressedOnTheOriginalError() {
        IOException original = new IOException("original");
        IllegalStateException cleanup = new IllegalStateException("cleanup");
        IOException actual = assertThrows(IOException.class, () -> DownloadBatches.run(
                List.of(1), 1, ignored -> { throw original; }, () -> {}, () -> { throw cleanup; }));
        assertSame(original, actual);
        assertArrayEquals(new Throwable[]{cleanup}, actual.getSuppressed());
    }

    private static void verifyBatches(int requested, int expected) throws Exception {
        CountDownLatch firstBatch = new CountDownLatch(expected);
        CountDownLatch fastTasksFinished = new CountDownLatch(expected - 1);
        CountDownLatch nextBatchStarted = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<Integer> work = IntStream.range(0, expected + 1).boxed().collect(Collectors.toList());
        DownloadBatches.run(work, requested, item -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                if (item < expected) {
                    firstBatch.countDown();
                    assertTrue(firstBatch.await(2, TimeUnit.SECONDS));
                    if (item == 0) {
                        assertTrue(fastTasksFinished.await(2, TimeUnit.SECONDS));
                        assertTrue(nextBatchStarted.await(2, TimeUnit.SECONDS));
                    } else {
                        fastTasksFinished.countDown();
                    }
                } else {
                    nextBatchStarted.countDown();
                }
            } finally {
                active.decrementAndGet();
            }
        }, () -> {}, () -> fail("Successful work should not be cancelled."));
        assertEquals(expected, peak.get());
        assertEquals(0, active.get());
    }
}
