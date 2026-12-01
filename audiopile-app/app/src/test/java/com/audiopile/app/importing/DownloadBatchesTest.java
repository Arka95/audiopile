package com.audiopile.app.importing;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.Assert.*;

/** Exercises bounded batches and cancellation using coordinated fake work, without native processes. */
public class DownloadBatchesTest {
    @Test(timeout = 5000) public void capsConcurrencyAtTenAndFinishesTheWholeBatchBeforeContinuing() throws Exception {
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
        }, () -> { cancelled.incrementAndGet(); release.countDown(); }));
        assertEquals(1, cancelled.get());
        assertEquals(0, active.get());
        assertEquals(0, started.getCount());
    }

    private static void verifyBatches(int requested, int expected) throws Exception {
        CountDownLatch firstBatch = new CountDownLatch(expected);
        CountDownLatch fastTasksFinished = new CountDownLatch(expected - 1);
        CountDownLatch nextBatchStarted = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger firstBatchCompleted = new AtomicInteger();
        List<Integer> work = IntStream.range(0, expected + 1).boxed().collect(Collectors.toList());
        DownloadBatches.run(work, requested, item -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                if (item < expected) {
                    firstBatch.countDown();
                    assertTrue(firstBatch.await(2, TimeUnit.SECONDS));
                    if (item == 0) {
                        assertTrue(fastTasksFinished.await(2, TimeUnit.SECONDS));
                        assertFalse(nextBatchStarted.await(100, TimeUnit.MILLISECONDS));
                    } else {
                        fastTasksFinished.countDown();
                    }
                    firstBatchCompleted.incrementAndGet();
                } else {
                    nextBatchStarted.countDown();
                    assertEquals(expected, firstBatchCompleted.get());
                }
            } finally {
                active.decrementAndGet();
            }
        }, () -> fail("Successful work should not be cancelled."));
        assertEquals(expected, peak.get());
        assertEquals(0, active.get());
    }
}
