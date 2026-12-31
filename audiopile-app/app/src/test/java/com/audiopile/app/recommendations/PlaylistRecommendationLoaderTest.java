package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises provider/cache/exclusion orchestration entirely offline with bounded fake sources. */
public class PlaylistRecommendationLoaderTest {
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final AtomicInteger calls = new AtomicInteger();
    private boolean offline;
    private List<LibraryTrack> owned = List.of();

    private static PlaylistEntry seed(String title) {
        return new PlaylistEntry(title + ".mp3", title, "Artist", 200);
    }

    private static OnlineTrack track(String title) {
        return new OnlineTrack("https://www.youtube.com/watch?v=AAAAAAAAAAA", title, "Other", 200);
    }

    private IRelatedTracksSource source() {
        return new IRelatedTracksSource() {
            public List<OnlineTrack> related(String query) throws Exception {
                calls.incrementAndGet();
                if (offline && query.endsWith("Bad")) throw new IOException("offline");
                return List.of(track(query.endsWith("Good") ? "Good result" : "Bad result"));
            }
            public String previewStream(String url) { throw new AssertionError("Unexpected preview"); }
        };
    }

    @After public void close() {
        network.shutdownNow();
    }

    @Test public void partialFailureRecoversAndCachesOnlySuccessfulSeeds() throws Exception {
        var loader = new PlaylistRecommendationLoader(source(), () -> owned, network);
        var entries = List.of(seed("Good"), seed("Bad"));
        offline = true;
        var partial = loader.load(entries, 0, Set.of());
        assertTrue(partial.partial());
        assertEquals(1, partial.tracks().size());
        offline = false;
        assertFalse(loader.load(entries, 0, Set.of()).partial());
        assertEquals(3, calls.get());
        loader.load(entries, 0, Set.of());
        assertEquals(3, calls.get());
    }

    @Test public void libraryIsRecheckedForCachedSeedsAndFailureIsClosed() throws Exception {
        var loader = new PlaylistRecommendationLoader(source(), () -> owned, network);
        var entries = List.of(seed("Good"));
        assertEquals(1, loader.load(entries, 0, Set.of()).tracks().size());
        owned = List.of(new LibraryTrack("audio", "Good result", "audio", "Good result", "Other", 1, 1));
        assertTrue(loader.load(entries, 0, Set.of()).tracks().isEmpty());
        assertEquals(1, calls.get());
        var unreadable = new PlaylistRecommendationLoader(source(), () -> {
            throw new IOException("Library unavailable");
        }, network);
        assertThrows(IOException.class, () -> unreadable.load(entries, 0, Set.of()));
        assertEquals(1, calls.get());
    }

    @Test public void removedSeedsDoNotInfluenceTheNewPlaylistAndEmptyNeedsNoIo() throws Exception {
        var loader = new PlaylistRecommendationLoader(source(), () -> owned, network);
        loader.load(List.of(seed("Good")), 0, Set.of());
        var result = loader.load(List.of(seed("Bad")), 0, Set.of());
        assertEquals(List.of("Bad result"), result.tracks().stream().map(OnlineTrack::title).toList());
        var empty = new PlaylistRecommendationLoader(source(), () -> {
            throw new AssertionError("Empty playlist must not scan");
        }, network);
        assertTrue(empty.load(List.of(), 0, Set.of()).tracks().isEmpty());
    }

    @Test public void completeProviderFailureIsRetryableOnTheSameLoader() throws Exception {
        var loader = new PlaylistRecommendationLoader(source(), () -> owned, network);
        offline = true;
        assertThrows(Exception.class, () -> loader.load(List.of(seed("Bad")), 0, Set.of()));
        offline = false;
        assertEquals(1, loader.load(List.of(seed("Bad")), 0, Set.of()).tracks().size());
    }

    @Test public void sixSeedsUseOnlyThreeConcurrentRequests() throws Exception {
        CountDownLatch started = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        IRelatedTracksSource blocked = new IRelatedTracksSource() {
            public List<OnlineTrack> related(String query) throws Exception {
                active.incrementAndGet();
                started.countDown();
                try { release.await(); return List.of(track(query)); }
                finally { active.decrementAndGet(); }
            }
            public String previewStream(String url) { throw new AssertionError("Unexpected preview"); }
        };
        ExecutorService owner = Executors.newSingleThreadExecutor();
        try {
            var loader = new PlaylistRecommendationLoader(blocked, List::of, network);
            var request = owner.submit(() -> loader.load(List.of(
                    seed("1"), seed("2"), seed("3"), seed("4"), seed("5"), seed("6")), 0, Set.of()));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertEquals(3, active.get());
            release.countDown();
            assertFalse(request.get(5, TimeUnit.SECONDS).tracks().isEmpty());
        } finally {
            release.countDown();
            owner.shutdownNow();
        }
    }
}
