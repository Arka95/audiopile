package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/** Exercises visible-only warming, cache reuse and cancellation ownership with entirely local fake transfers. */
public class RecommendationPrefetchTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder(new File("build"));
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final ExecutorService explicit = Executors.newSingleThreadExecutor();

    @After public void closeExecutors() throws Exception {
        workers.shutdownNow();
        explicit.shutdownNow();
        assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
        assertTrue(explicit.awaitTermination(3, TimeUnit.SECONDS));
    }

    @Test public void onlyDisplayedThreeFiveEightWarmAndReplayReusesTransfersAcrossDisableReenable() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        var transfers = new AtomicInteger();
        var warmer = new RecommendationPrefetch(workers, (track, control) -> {
            control.protect(() -> cache.hasOtherConsumers(track.url()));
            try (var audio = cache.acquire(track.url(), directory -> {
                control.check();
                transfers.incrementAndGet();
                return audio(directory);
            })) { control.check(); }
        });
        var batches = new RecommendationBatches(3);
        batches.update(tracks(20));
        warmer.rendered(false, batches.visible(), 0);
        assertEquals(0, transfers.get());
        for (int count : new int[] {3, 5, 8}) {
            batches.setTrackCount(count);
            warmer.rendered(true, batches.visible(), count);
            await(() -> transfers.get() == count);
            for (OnlineTrack track : batches.visible()) {
                try (var replay = cache.acquire(track.url(), directory -> {
                    throw new AssertionError("A displayed recording must reuse its warming transfer.");
                })) { assertEquals(3, replay.file().length()); }
            }
            warmer.rendered(true, batches.visible(), count);
            assertEquals(count, transfers.get());
        }
        warmer.close();
        warmer.rendered(true, batches.visible(), 9);
        for (OnlineTrack track : batches.visible()) {
            try (var retained = cache.acquire(track.url(), directory -> {
                throw new AssertionError("Disable must preserve completed temporary audio.");
            })) { assertEquals(3, retained.file().length()); }
        }
        assertEquals(8, transfers.get());
        warmer.close();
    }

    @Test public void obsoleteRowsStopBeforeReplacementRenderAndDisableStopsOnlyItsNewBackgroundTask() throws Exception {
        var started = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var replacementStarted = new CountDownLatch(1);
        var replacementCancelled = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var warmer = new RecommendationPrefetch(workers, (track, control) -> {
            int attempt = calls.incrementAndGet();
            (attempt == 1 ? started : replacementStarted).countDown();
            try {
                while (true) {
                    control.check();
                    Thread.sleep(5);
                }
            } catch (InterruptedException stopped) {
                (attempt == 1 ? cancelled : replacementCancelled).countDown();
                throw stopped;
            }
        });
        warmer.rendered(true, tracks(1), 0);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        warmer.retain(List.of());
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
        warmer.rendered(true, tracks(2).subList(1, 2), 1);
        assertTrue(replacementStarted.await(2, TimeUnit.SECONDS));
        warmer.close();
        assertTrue(replacementCancelled.await(2, TimeUnit.SECONDS));
        warmer.rendered(false, tracks(8), 2);
        assertEquals(2, calls.get());
    }

    @Test public void retiredBackgroundProducerSurvivesJoinedPermanentConsumerWithoutAnotherTransfer() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var transfers = new AtomicInteger();
        var cancelledOwners = new AtomicInteger();
        var warmer = new RecommendationPrefetch(workers, (track, control) -> {
            control.protect(() -> cache.hasOtherConsumers(track.url()));
            try (var prepared = cache.acquire(track.url(), directory -> {
                transfers.incrementAndGet();
                control.owner(cancelledOwners::incrementAndGet);
                started.countDown();
                try {
                    while (!finish.await(5, TimeUnit.MILLISECONDS)) control.check();
                    control.check();
                    return audio(directory);
                } finally { control.owner(null); }
            })) { control.check(); }
        });
        warmer.rendered(true, tracks(1), 0);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        var permanent = explicit.submit(() -> {
            try (var prepared = cache.acquire("u0", directory -> {
                throw new AssertionError("The explicit consumer must join the background producer.");
            })) { return prepared.file().length(); }
        });
        await(() -> cache.hasOtherConsumers("u0"));
        warmer.close();
        assertEquals(0, cancelledOwners.get());
        finish.countDown();
        assertEquals(3L, (long) permanent.get(2, TimeUnit.SECONDS));
        assertEquals(1, transfers.get());
    }

    @Test public void disabledJoinedPreviewDetachesAndDoesNotKeepObsoleteBackgroundTransferAlive() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var previewDisabled = new AtomicBoolean();
        var warmer = new RecommendationPrefetch(workers, (track, control) -> {
            control.protect(() -> cache.hasOtherConsumers(track.url()));
            try (var prepared = cache.acquire(track.url(), directory -> {
                started.countDown();
                try {
                    while (true) {
                        control.check();
                        Thread.sleep(5);
                    }
                } finally { stopped.countDown(); }
            })) { fail("A retired unshared transfer must not complete."); }
        });
        warmer.rendered(true, tracks(1), 0);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        var preview = explicit.submit(() -> {
            try (var prepared = cache.acquire("u0", (directory, progress) -> {
                throw new AssertionError("The preview must join the existing transfer.");
            }, ignored -> {}, () -> {
                if (previewDisabled.get()) throw new InterruptedException();
            })) {
                return false;
            } catch (InterruptedException cancelled) { return true; }
        });
        await(() -> cache.hasOtherConsumers("u0"));
        warmer.close();
        previewDisabled.set(true);
        assertTrue(preview.get(2, TimeUnit.SECONDS));
        assertTrue(stopped.await(2, TimeUnit.SECONDS));
    }

    private static File audio(File directory) throws Exception {
        return Files.write(new File(directory, "recording.m4a").toPath(), new byte[] {1, 2, 3}).toFile();
    }

    private static List<OnlineTrack> tracks(int count) {
        return IntStream.range(0, count).mapToObj(index ->
                new OnlineTrack("u" + index, "Song " + index, "Artist " + index, 200)).toList();
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue("The bounded asynchronous operation did not complete.", condition.getAsBoolean());
    }
}
