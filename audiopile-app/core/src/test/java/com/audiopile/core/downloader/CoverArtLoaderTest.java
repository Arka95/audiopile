package com.audiopile.core.downloader;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.*;
/** Optional cover art transport uses fake HTTP and normalization, without network or Android execution. */
public class CoverArtLoaderTest {
    private final List<CoverArtLoader.Cache> caches = new ArrayList<>();
    private CoverArtLoader.Cache cache() {
        CoverArtLoader.Cache cache = new CoverArtLoader.Cache(new File("build/cover art-test-cache"));
        caches.add(cache);
        return cache;
    }

    @After public void cleanup() throws Exception {
        for (CoverArtLoader.Cache cache : caches) cache.close();
    }
    private static final String TRACK_COVER_ART = "https://images.example/track.jpg";
    private static final String PLAYLIST = "https://images.example/playlist.jpg";
    private static final ProviderTrack TRACK = new ProviderTrack(
            "id", "Song", "Artist", "Album", 1, 1, "", TRACK_COVER_ART, PLAYLIST);

    @Test public void keepsAudioCoverArtAndReusesNormalizedImagesAcrossOccurrences() throws Exception {
        List<String> reads = new ArrayList<>();
        try (CoverArtLoader loader = loader(url -> {
            reads.add(url);
            return response(new byte[]{1}, 1);
        }, image -> new byte[]{8, 9}, cache(), () -> {})) {
            assertArrayEquals(new byte[]{8, 9}, loader.load(TRACK));
            assertArrayEquals(new byte[]{8, 9}, loader.load(TRACK));
            assertEquals(List.of(TRACK_COVER_ART), reads);
        }
    }

    @Test public void invalidTrackArtFallsBackAndMissingImagesDoNotBlockAudio() throws Exception {
        List<String> reads = new ArrayList<>();
        try (CoverArtLoader loader = loader(url -> {
            reads.add(url);
            return response(new byte[]{(byte) (url.equals(TRACK_COVER_ART) ? 0 : 1)}, 1);
        }, image -> {
            if (image[0] == 0) throw new java.io.IOException("Not an image");
            return new byte[]{7};
        }, cache(), () -> {})) {
            assertArrayEquals(new byte[]{7}, loader.load(TRACK));
            assertEquals(List.of(TRACK_COVER_ART, PLAYLIST), reads);
        }
        try (CoverArtLoader loader = loader(url -> { throw new java.io.IOException(); },
                image -> image, cache(), () -> {})) {
            assertNull(loader.load(TRACK));
        }
    }

    @Test public void missingCoverArtUsesOnlyPlaylistReferencesWithoutOpeningTrackPages() throws Exception {
        List<String> reads = new ArrayList<>();
        ProviderTrack track = new ProviderTrack("spotify:original", "Song", "Artist", "", 1, 120,
                "https://open.spotify.com/track/0ofHAoxe9vBkTCp2UQIavz", "", PLAYLIST);
        try (CoverArtLoader loader = loader(url -> {
            reads.add(url);
            return response(new byte[]{1}, 1);
        }, image -> new byte[]{7}, cache(), () -> {})) {
            assertArrayEquals(new byte[]{7}, loader.load(track));
            assertNull(loader.load(track.withCoverArt("", "")));
            assertEquals(List.of(PLAYLIST), reads);
        }
    }

    @Test public void rejectsOversizedBodiesAndInsecureSourcesBeforeNormalization() throws Exception {
        List<String> reads = new ArrayList<>();
        try (CoverArtLoader loader = loader(url -> {
            reads.add(url);
            return response(new byte[2 * 1024 * 1024 + 1], -1);
        }, image -> { fail("Oversized responses must not decode."); return image; },
                cache(), () -> {})) {
            assertNull(loader.load(TRACK.withCoverArt("http://images.example/track.jpg", PLAYLIST)));
            assertEquals(List.of(PLAYLIST), reads);
        }
    }

    @Test public void cancellationDisconnectsTheOwnedCoverArtConnectionWithoutTryingFallback() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        HttpAudioDownloaderTest.FakeConnection connection = response(new byte[]{1}, 1);
        try (CoverArtLoader loader = loader(url -> connection, image -> {
            cancelled.set(true);
            return image;
        }, cache(), () -> {
            if (cancelled.get()) throw new InterruptedException();
        })) {
            assertThrows(InterruptedException.class, () -> loader.load(TRACK));
            assertTrue(connection.disconnected);
        }
    }

    @Test(timeout = 5000) public void concurrentRequestsAndMoreThanSixteenUrlsAreFetchedOnce() throws Exception {
            CoverArtLoader.Cache shared = cache();
            AtomicInteger reads = new AtomicInteger();
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch secondAttempt = new CountDownLatch(1);
            CountDownLatch secondFetch = new CountDownLatch(1);
            HttpAudioDownloader.IConnections connections = url -> {
                if (reads.incrementAndGet() == 2) secondFetch.countDown();
                if (url.equals(TRACK_COVER_ART)) {
                    started.countDown();
                    try { assertTrue(release.await(2, TimeUnit.SECONDS)); }
                    catch (InterruptedException error) { throw new java.io.IOException(error); }
                }
                return response(new byte[]{1}, 1);
            };
            var executor = Executors.newFixedThreadPool(2);
            try (CoverArtLoader first = loader(connections, image -> image, shared, () -> {});
                 CoverArtLoader second = loader(connections, image -> image, shared, () -> {})) {
                var a = executor.submit(() -> first.load(TRACK));
                assertTrue(started.await(2, TimeUnit.SECONDS));
                var b = executor.submit(() -> {
                    secondAttempt.countDown();
                    return second.load(TRACK);
                });
                assertTrue(secondAttempt.await(2, TimeUnit.SECONDS));
                assertFalse(secondFetch.await(100, TimeUnit.MILLISECONDS));
                release.countDown();
                assertArrayEquals(new byte[]{1}, a.get());
                assertArrayEquals(new byte[]{1}, b.get());
                for (int i = 0; i < 20; i++) {
                    first.load(TRACK.withCoverArt("https://images.example/" + i, ""));
                }
                assertArrayEquals(new byte[]{1}, second.load(TRACK));
                assertEquals(21, reads.get());
            } finally {
                release.countDown();
                executor.shutdownNow();
            }
        }

        @Test public void cancelledChildDoesNotCacheMissOrPoisonAnotherChild() throws Exception {
            CoverArtLoader.Cache shared = cache();
            AtomicInteger reads = new AtomicInteger();
            AtomicBoolean cancelled = new AtomicBoolean(true);
            try (CoverArtLoader first = loader(url -> {
                     reads.incrementAndGet();
                     return response(new byte[]{1}, 1);
                 }, image -> { cancelled.set(true); return image; }, shared,
                         () -> { if (cancelled.get()) throw new InterruptedException(); });
                 CoverArtLoader second = loader(url -> {
                     reads.incrementAndGet();
                     return response(new byte[]{2}, 1);
                 }, image -> image, shared, () -> {})) {
                cancelled.set(false);
                assertThrows(InterruptedException.class, () -> first.load(TRACK));
                assertArrayEquals(new byte[]{2}, second.load(TRACK));
                assertEquals(2, reads.get());
            }
        }
    @Test public void cacheKeepsMissesAndDeletesOnlyItsOwnFiles() throws Exception {
        File parent = new File("build/cover art-owned-" + java.util.UUID.randomUUID());
        assertTrue(parent.mkdirs());
        File unrelated = new File(parent, "unrelated");
        java.nio.file.Files.write(unrelated.toPath(), new byte[]{5});
        CoverArtLoader.Cache shared = new CoverArtLoader.Cache(parent);
        AtomicInteger reads = new AtomicInteger();
        try {
            try (CoverArtLoader loader = loader(url -> {
                reads.incrementAndGet();
                throw new java.io.IOException("missing");
            }, image -> image, shared, () -> {})) {
                assertNull(loader.load(TRACK.withCoverArt(TRACK_COVER_ART, "")));
                assertNull(loader.load(TRACK.withCoverArt(TRACK_COVER_ART, "")));
                assertEquals(1, reads.get());
            }
            shared.close();
            assertTrue(unrelated.isFile());
            assertEquals(1, parent.list().length);
        } finally {
            java.nio.file.Files.deleteIfExists(unrelated.toPath());
            java.nio.file.Files.deleteIfExists(parent.toPath());
        }
    }

    @Test public void unreadableCoverArtIsCountedAsAFailedResize() throws Exception {
        ImportMetrics metrics = new ImportMetrics("run");
        try (CoverArtLoader loader = new CoverArtLoader(url -> response(new byte[]{1}, 1),
                image -> { throw new java.io.IOException("Not an image"); }, cache(), () -> {}, metrics::measure)) {
            assertNull(loader.load(TRACK.withCoverArt(TRACK_COVER_ART, "")));
        }

        assertEquals(0, metrics.snapshot().stages().get("cover_art_fetch").failures());
        assertEquals(1, metrics.snapshot().stages().get("cover_art_resize").failures());
    }

    /** Builds a loader whose step timings are discarded. */
    private static CoverArtLoader loader(HttpAudioDownloader.IConnections connections,
            CoverArtLoader.INormalizer normalizer, CoverArtLoader.Cache cache, ICancellation stop) {
        return new CoverArtLoader(connections, normalizer, cache, stop, new ImportMetrics("test")::measure);
    }

    private static HttpAudioDownloaderTest.FakeConnection response(byte[] bytes, long length)
            throws java.io.IOException {
        return new HttpAudioDownloaderTest.FakeConnection(200, bytes, length, null);
    }
}
