package com.audiopile.app.importing.audio;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;
import org.junit.After;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;

import static org.junit.Assert.*;

/** Optional cover transport uses fake HTTP and normalization, without network or Android execution. */
public class ArtworkLoaderTest {
    private final List<ArtworkLoader.Cache> caches = new ArrayList<>();
    private ArtworkLoader.Cache cache() {
        ArtworkLoader.Cache cache = new ArtworkLoader.Cache(new File("build/artwork-test-cache"));
        caches.add(cache);
        return cache;
    }

    @After public void cleanup() throws Exception {
        for (ArtworkLoader.Cache cache : caches) cache.close();
    }
    private static final String SONG = "https://images.example/song.jpg";
    private static final String PLAYLIST = "https://images.example/playlist.jpg";
    private static final RemoteTrack TRACK = new RemoteTrack(
            "id", "Song", "Artist", "Album", 1, 1, "", SONG, PLAYLIST);

    @Test public void keepsRecordingArtworkAndReusesNormalizedImagesAcrossOccurrences() throws Exception {
        List<String> reads = new ArrayList<>();
        try (ArtworkLoader loader = new ArtworkLoader(url -> {
            reads.add(url);
            return response(new byte[]{1}, 1);
        }, image -> new byte[]{8, 9}, cache(), () -> {})) {
            assertArrayEquals(new byte[]{8, 9}, loader.load(TRACK));
            assertArrayEquals(new byte[]{8, 9}, loader.load(TRACK));
            assertEquals(List.of(SONG), reads);
        }
    }

    @Test public void invalidSongArtFallsBackAndMissingImagesDoNotBlockAudio() throws Exception {
        List<String> reads = new ArrayList<>();
        try (ArtworkLoader loader = new ArtworkLoader(url -> {
            reads.add(url);
            return response(new byte[]{(byte) (url.equals(SONG) ? 0 : 1)}, 1);
        }, image -> {
            if (image[0] == 0) throw new java.io.IOException("Not an image");
            return new byte[]{7};
        }, cache(), () -> {})) {
            assertArrayEquals(new byte[]{7}, loader.load(TRACK));
            assertEquals(List.of(SONG, PLAYLIST), reads);
        }
        try (ArtworkLoader loader = new ArtworkLoader(url -> { throw new java.io.IOException(); },
                image -> image, cache(), () -> {})) {
            assertNull(loader.load(TRACK));
        }
    }

    @Test public void missingArtworkUsesOnlyPlaylistReferencesWithoutOpeningTrackPages() throws Exception {
        List<String> reads = new ArrayList<>();
        RemoteTrack track = new RemoteTrack("spotify:original", "Song", "Artist", "", 1, 120,
                "https://open.spotify.com/track/0ofHAoxe9vBkTCp2UQIavz", "", PLAYLIST);
        try (ArtworkLoader loader = new ArtworkLoader(url -> {
            reads.add(url);
            return response(new byte[]{1}, 1);
        }, image -> new byte[]{7}, cache(), () -> {})) {
            assertArrayEquals(new byte[]{7}, loader.load(track));
            assertNull(loader.load(track.withArtwork("", "")));
            assertEquals(List.of(PLAYLIST), reads);
        }
    }

    @Test public void rejectsOversizedBodiesAndInsecureSourcesBeforeNormalization() throws Exception {
        List<String> reads = new ArrayList<>();
        try (ArtworkLoader loader = new ArtworkLoader(url -> {
            reads.add(url);
            return response(new byte[2 * 1024 * 1024 + 1], -1);
        }, image -> { fail("Oversized responses must not decode."); return image; },
                cache(), () -> {})) {
            assertNull(loader.load(TRACK.withArtwork("http://images.example/song.jpg", PLAYLIST)));
            assertEquals(List.of(PLAYLIST), reads);
        }
    }

    @Test public void cancellationDisconnectsTheOwnedArtworkConnectionWithoutTryingFallback() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        HttpAudioTransferTest.FakeConnection connection = response(new byte[]{1}, 1);
        try (ArtworkLoader loader = new ArtworkLoader(url -> connection, image -> {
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
            ArtworkLoader.Cache shared = cache();
            AtomicInteger reads = new AtomicInteger();
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch secondAttempt = new CountDownLatch(1);
            CountDownLatch secondFetch = new CountDownLatch(1);
            HttpAudioTransfer.Connections connections = url -> {
                if (reads.incrementAndGet() == 2) secondFetch.countDown();
                if (url.equals(SONG)) {
                    started.countDown();
                    try { assertTrue(release.await(2, TimeUnit.SECONDS)); }
                    catch (InterruptedException error) { throw new java.io.IOException(error); }
                }
                return response(new byte[]{1}, 1);
            };
            var executor = Executors.newFixedThreadPool(2);
            try (ArtworkLoader first = new ArtworkLoader(connections, image -> image, shared, () -> {});
                 ArtworkLoader second = new ArtworkLoader(connections, image -> image, shared, () -> {})) {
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
                    first.load(TRACK.withArtwork("https://images.example/" + i, ""));
                }
                assertArrayEquals(new byte[]{1}, second.load(TRACK));
                assertEquals(21, reads.get());
            } finally {
                release.countDown();
                executor.shutdownNow();
            }
        }

        @Test public void cancelledChildDoesNotCacheMissOrPoisonAnotherChild() throws Exception {
            ArtworkLoader.Cache shared = cache();
            AtomicInteger reads = new AtomicInteger();
            AtomicBoolean cancelled = new AtomicBoolean(true);
            try (ArtworkLoader first = new ArtworkLoader(url -> {
                     reads.incrementAndGet();
                     return response(new byte[]{1}, 1);
                 }, image -> { cancelled.set(true); return image; }, shared,
                         () -> { if (cancelled.get()) throw new InterruptedException(); });
                 ArtworkLoader second = new ArtworkLoader(url -> {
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
        File parent = new File("build/artwork-owned-" + java.util.UUID.randomUUID());
        assertTrue(parent.mkdirs());
        File unrelated = new File(parent, "unrelated");
        java.nio.file.Files.write(unrelated.toPath(), new byte[]{5});
        ArtworkLoader.Cache shared = new ArtworkLoader.Cache(parent);
        AtomicInteger reads = new AtomicInteger();
        try {
            try (ArtworkLoader loader = new ArtworkLoader(url -> {
                reads.incrementAndGet();
                throw new java.io.IOException("missing");
            }, image -> image, shared, () -> {})) {
                assertNull(loader.load(TRACK.withArtwork(SONG, "")));
                assertNull(loader.load(TRACK.withArtwork(SONG, "")));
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

    private static HttpAudioTransferTest.FakeConnection response(byte[] bytes, long length)
            throws java.io.IOException {
        return new HttpAudioTransferTest.FakeConnection(200, bytes, length, null);
    }
}
