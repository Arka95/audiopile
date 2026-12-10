package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CopyOnWriteArrayList;

/** Exercises retained temporary bytes, twenty-slot admission, playback protection and publication without media. */
public class TemporaryRecommendationAudioTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder(new File("build"));
    private final AtomicInteger downloads = new AtomicInteger();

    private File download(File directory) throws IOException {
        downloads.incrementAndGet();
        return Files.write(new File(directory, "audio.m4a").toPath(), new byte[]{1, 2, 3}).toFile();
    }

    @Test public void stopReplayAndNewScreenReuseCompleteBytesWithoutFetchingAgain() throws Exception {
        File directory = temp.newFolder();
        var cache = new TemporaryRecommendationAudio(directory);
        File first;
        try (var preview = cache.acquire("song", this::download)) {
            first = preview.file();
            preview.played();
        }
        try (var replay = cache.acquire("song", this::download)) { assertEquals(first, replay.file()); }
        try (var reopened = new TemporaryRecommendationAudio(directory).acquire("song", this::download)) {
            assertEquals(first, reopened.file());
        }
        assertEquals(1, downloads.get());
    }

    @Test public void atTwentyEvictsLeastRecentlyPlayedAndNeverTheProtectedRecording() throws Exception {
        File directory = temp.newFolder();
        var cache = new TemporaryRecommendationAudio(directory);
        for (int i = 0; i < 20; i++) try (var audio = cache.acquire("song" + i, this::download)) {
            audio.played();
        }
        try (var protectedAudio = cache.acquire("song0", this::download);
             var newAudio = cache.acquire("new", this::download)) {
            assertTrue(protectedAudio.file().exists());
            assertTrue(newAudio.file().exists());
            assertEquals(20, directory.listFiles(File::isDirectory).length);
        }
        assertEquals(21, downloads.get());
    }

    @Test public void lruUsesActualPlaybackAndFullProtectedCapacityRecoversAfterRelease() throws Exception {
        AtomicLong clock = new AtomicLong(1000);
        File directory = temp.newFolder();
        var cache = new TemporaryRecommendationAudio(directory, 2, () -> clock.addAndGet(1000));
        try (var a = cache.acquire("a", this::download)) { a.played(); }
        try (var b = cache.acquire("b", this::download)) { b.played(); }
        try (var a = cache.acquire("a", this::download)) { a.played(); }
        try (var c = cache.acquire("c", this::download);
             var a = cache.acquire("a", this::download)) {
            assertFalse(new File(directory, "b").exists());
            assertThrows(TemporaryRecommendationAudio.FullException.class, () -> cache.acquire("d", this::download));
        }
        try (var d = cache.acquire("d", this::download)) { assertTrue(d.file().exists()); }
    }

    @Test public void failedPublicationRetainsBytesSuccessfulPromotionWaitsForPlaybackLease() throws Exception {
        File directory = temp.newFolder();
        File permanent = temp.newFile("permanent.m4a");
        var cache = new TemporaryRecommendationAudio(directory);
        try (var failedAdd = cache.acquire("song", this::download)) {
            assertThrows(IOException.class, () -> failedAdd.publish(audio -> {
                throw new IOException("Destination unavailable");
            }));
        }
        try (var playing = cache.acquire("song", this::download)) {
            try (var publishing = cache.acquire("song", this::download)) {
                publishing.publish(audio -> Files.copy(audio.toPath(), permanent.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING));
            }
            assertTrue(playing.file().exists());
        }
        assertFalse(new File(directory, "song").exists());
        assertEquals(3, permanent.length());
        assertEquals(1, downloads.get());
    }

    @Test public void partialOrTruncatedArtifactsAreCompletedBeforeReuseAndFailuresCanRetry() throws Exception {
        File directory = temp.newFolder();
        var cache = new TemporaryRecommendationAudio(directory);
        assertThrows(IOException.class, () -> cache.acquire("song", destination -> {
            Files.write(new File(destination, "partial").toPath(), new byte[]{1});
            throw new IOException("Transfer interrupted");
        }));
        File complete;
        try (var retry = cache.acquire("song", this::download)) { complete = retry.file(); }
        Files.write(complete.toPath(), new byte[]{1});
        try (var repaired = cache.acquire("song", this::download)) { assertEquals(3, repaired.file().length()); }
        assertEquals(2, downloads.get());
    }

    @Test public void concurrentPreviewAndEitherDestinationJoinOneDownload() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(3);
        try {
            var preview = pool.submit(() -> cache.acquire("song", directory -> {
                started.countDown();
                finish.await();
                return download(directory);
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var add = pool.submit(() -> cache.acquire("song", this::download));
            finish.countDown();
            try (var first = preview.get(5, TimeUnit.SECONDS); var second = add.get(5, TimeUnit.SECONDS)) {
                assertEquals(first.file(), second.file());
            }
            assertEquals(1, downloads.get());
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    @Test public void durableAddReacquiresWhenItsPreviewProducerIsCancelled() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        File permanent = temp.newFile("published.m4a");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch joined = new CountDownLatch(1);
        var addProgress = new CopyOnWriteArrayList<Integer>();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var preview = pool.submit(() -> cache.acquire("song", (directory, progress) -> {
                progress.accept(25);
                started.countDown();
                new CountDownLatch(1).await();
                throw new AssertionError("The preview producer must be interrupted");
            }, ignored -> {}));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var durableAdd = pool.submit(() -> {
                try (var audio = cache.acquire("song", (directory, progress) -> download(directory), percent -> {
                    addProgress.add(percent);
                    if (percent == 25) joined.countDown();
                })) {
                    audio.publish(file -> Files.copy(file.toPath(), permanent.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING));
                }
                return permanent.length();
            });
            assertTrue(joined.await(5, TimeUnit.SECONDS));
            assertTrue(preview.cancel(true));
            assertEquals(Long.valueOf(3), durableAdd.get(5, TimeUnit.SECONDS));
            assertTrue(addProgress.contains(25));
            assertTrue(addProgress.contains(100));
            assertEquals(1, downloads.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void lateJoinerReceivesCurrentAndFutureProgressAndItsCancellationDetachesOnlyItself() throws Exception {
        var cache = new TemporaryRecommendationAudio(temp.newFolder());
        var previewProgress = new CopyOnWriteArrayList<Integer>();
        var joinedProgress = new CopyOnWriteArrayList<Integer>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch joined = new CountDownLatch(1);
        CountDownLatch advance = new CountDownLatch(1);
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch detached = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var preview = pool.submit(() -> cache.acquire("song", (directory, progress) -> {
                progress.accept(10);
                started.countDown();
                advance.await();
                progress.accept(60);
                finish.await();
                return download(directory);
            }, previewProgress::add));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var other = pool.submit(() -> {
                try {
                    return cache.acquire("song", (directory, progress) -> {
                        throw new AssertionError("Joining progress must not start another transfer");
                    }, percent -> {
                        joinedProgress.add(percent);
                        if (percent == 10) joined.countDown();
                        if (percent == 60) received.countDown();
                    });
                } finally {
                    detached.countDown();
                }
            });
            assertTrue(joined.await(5, TimeUnit.SECONDS));
            advance.countDown();
            assertTrue(received.await(5, TimeUnit.SECONDS));
            other.cancel(true);
            assertTrue(detached.await(5, TimeUnit.SECONDS));
            finish.countDown();
            try (var audio = preview.get(5, TimeUnit.SECONDS)) { assertEquals(3, audio.file().length()); }
            assertTrue(previewProgress.contains(100));
            assertEquals(java.util.List.of(10, 60), joinedProgress);
            assertEquals(1, downloads.get());
        } finally {
            advance.countDown();
            finish.countDown();
            pool.shutdownNow();
        }
    }
}
