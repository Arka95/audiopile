package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises actual private-file reloads, exact identities, durable pruning and refresh-failure recovery. */
public class RecommendationSnapshotsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder(new File("build"));

    private static List<OnlineTrack> tracks(int start, int count) {
        List<OnlineTrack> tracks = new ArrayList<>();
        for (int i = start; i < start + count; i++) {
            tracks.add(new OnlineTrack("https://www.youtube.com/watch?v=" + String.format("%011d", i),
                    "Song " + i, "Artist " + i, 200));
        }
        return tracks;
    }

    private static RecommendationSnapshots.Snapshot snapshot(int start) {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(start, 24));
        return new RecommendationSnapshots.Snapshot(batches.save(), 2, false, true);
    }

    @Test public void reloadFiltersOldVlogRowsButPreservesCleanedMusicFromTheSameChannel() throws Exception {
        var vlog = new OnlineTrack("https://www.youtube.com/watch?v=AAAAAAAAAAA",
                "Sorry everyone, I cannot do this anymore", "Weekend Vlogs", 200);
        var coverArt = OnlineRecommender.normalize(new OnlineTrack("https://www.youtube.com/watch?v=BBBBBBBBBBB",
                "Tomorrow (Official Music Video)", "Weekend Vlogs", 200));
        var music = tracks(0, 1).get(0);
        var oldRows = List.of(vlog, coverArt, music);
        var store = new RecommendationSnapshots(temp.newFolder());
        store.save("root", "playlist", new RecommendationSnapshots.Snapshot(
                new RecommendationBatches.Saved(oldRows, oldRows, List.of(), List.of(), 3),
                0, false, true));

        var restored = store.load("root", "playlist", Map.of()).batches();
        assertEquals(List.of(coverArt, music), restored.visible());
        assertFalse(restored.ranked().contains(vlog));
        assertEquals(List.of(coverArt, music), OnlineRecommender.unowned(
                restored.ranked(), List.of(), List.of(), java.util.Set.of()));
    }

    @Test public void firstLoadAndNewInstanceReopenKeepExactOrderWithoutCallingProvider() throws Exception {
        File directory = temp.newFolder();
        var store = new RecommendationSnapshots(directory);
        AtomicInteger providers = new AtomicInteger();
        var initial = store.loadOrFetch("root", "playlist", Map.of(), () -> {
            providers.incrementAndGet();
            return snapshot(0);
        });
        var batches = new RecommendationBatches(8);
        batches.restore(initial.batches());
        batches.next();
        var last = new RecommendationSnapshots.Snapshot(batches.save(), 3, true, true);
        store.save("root", "playlist", last);
        var reopened = new RecommendationSnapshots(directory).loadOrFetch("root", "playlist", Map.of(), () -> {
            providers.incrementAndGet();
            throw new AssertionError("Reopen must not call a provider.");
        });
        assertEquals(batches.visible(), reopened.batches().visible());
        assertEquals(3, reopened.round());
        assertTrue(reopened.partial());
        assertEquals(1, providers.get());
    }

    @Test public void rootsAndExactPlaylistUrisNeverShareListsOrHistory() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        store.save("rootA", "playlistA", snapshot(0));
        store.save("rootA", "playlistB", snapshot(30));
        store.save("rootB", "playlistA", snapshot(60));
        store.added("rootA", tracks(0, 1).get(0));
        assertFalse(store.load("rootA", "playlistA", Map.of()).batches().visible().contains(tracks(0, 1).get(0)));
        assertEquals(tracks(30, 8), store.load("rootA", "playlistB", Map.of()).batches().visible());
        assertEquals(tracks(60, 8), store.load("rootB", "playlistA", Map.of()).batches().visible());
        assertNull(store.load("rootB", "playlistB", Map.of()));
    }

    @Test public void explicitAliasChainsMigrateRenameButUnrelatedReplacementDoesNotInherit() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        store.save("root", "old-uri", snapshot(0));
        var aliases = Map.of("old-uri", "rewrite-uri", "rewrite-uri", "renamed-uri");
        assertEquals(tracks(0, 8), store.load("root", "renamed-uri", aliases).batches().visible());
        assertEquals(tracks(0, 8), store.load("root", "renamed-uri", Map.of()).batches().visible());
        assertNull(store.load("root", "same-name-new-unrelated-uri", aliases));
        assertNull(store.load("different-root", "renamed-uri", aliases));
        assertThrows(IOException.class, () -> store.load("root", "loopA", Map.of("loopA", "loopB", "loopB", "loopA")));
    }

    @Test public void manualRefreshFailureLeavesLastSuccessfulRowsAndOrderAcrossReload() throws Exception {
        File directory = temp.newFolder();
        var store = new RecommendationSnapshots(directory);
        var last = snapshot(30);
        store.save("root", "playlist", last);
        assertThrows(IOException.class, () -> store.refresh("root", "playlist", () -> {
            throw new IOException("fake offline");
        }));
        var reopened = new RecommendationSnapshots(directory).load("root", "playlist", Map.of());
        assertEquals(last.batches().visible(), reopened.batches().visible());
        assertEquals(last.round(), reopened.round());
        assertTrue(reopened.successful());
    }

    @Test public void swipeAndOffScreenSuccessfulAddsCannotResurrectEvenAfterStaleSave() throws Exception {
        File directory = temp.newFolder();
        var store = new RecommendationSnapshots(directory);
        var stale = snapshot(0);
        store.save("root", "playlistA", stale);
        store.save("root", "playlistB", stale);
        store.save("otherRoot", "playlistA", stale);
        var dismissed = new RecommendationBatches(8);
        dismissed.restore(stale.batches());
        dismissed.dismiss(tracks(0, 1).get(0));
        store.save("root", "playlistA", new RecommendationSnapshots.Snapshot(
                dismissed.save(), stale.round(), false, true));
        store.added("root", tracks(1, 1).get(0));
        store.save("root", "playlistA", stale);
        var reopened = new RecommendationSnapshots(directory).load("root", "playlistA", Map.of());
        assertEquals(tracks(2, 8), reopened.batches().visible());
        assertFalse(store.load("root", "playlistB", Map.of()).batches().visible().contains(tracks(1, 1).get(0)));
        assertEquals(tracks(0, 8), store.load("otherRoot", "playlistA", Map.of()).batches().visible());
    }

    @Test public void failedFirstLoadRequiresExplicitRefreshInsteadOfImplicitNavigationRetry() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IOException.class, () -> store.loadOrFetch("root", "playlist", Map.of(), () -> {
            calls.incrementAndGet();
            throw new IOException("fake offline");
        }));
        var reopened = store.loadOrFetch("root", "playlist", Map.of(), () -> {
            throw new AssertionError("Navigation must not retry a provider.");
        });
        assertFalse(reopened.successful());
        assertEquals(1, calls.get());
        assertEquals(tracks(0, 8), store.refresh("root", "playlist", () -> snapshot(0)).batches().visible());
    }

    @Test public void newerRefreshedListWinsOverDelayedOlderScreenRemovalWrite() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        var older = snapshot(0);
        store.save("root", "playlist", older);
        var refreshed = store.refresh("root", "playlist", () -> snapshot(30));
        var delayed = new RecommendationBatches(8);
        delayed.restore(older.batches());
        delayed.dismiss(tracks(0, 1).get(0));
        store.save("root", "playlist", new RecommendationSnapshots.Snapshot(
                delayed.save(), 0, false, true, older.revision()));
        var loaded = store.load("root", "playlist", Map.of());
        assertEquals(refreshed.batches().visible(), loaded.batches().visible());
        assertTrue(loaded.batches().dismissed().contains(OnlineRecommender.trackKey(tracks(0, 1).get(0))));
    }

    @Test public void disabledFirstLoadNeverCallsProviderOrInitializesWhileReenableCanLoadOnce() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        AtomicInteger calls = new AtomicInteger();
        assertNull(store.loadOrFetch("root", "playlist", Map.of(), new RecommendationSettings(false, 5), () -> {
            calls.incrementAndGet();
            return snapshot(0);
        }));
        assertEquals(0, calls.get());
        var loaded = store.loadOrFetch("root", "playlist", Map.of(), new RecommendationSettings(true, 5), () -> {
            calls.incrementAndGet();
            return snapshot(0);
        });
        var disabled = store.loadOrFetch("root", "playlist", Map.of(), new RecommendationSettings(false, 3), () -> {
            throw new AssertionError("Disabled recommendations must not contact a provider.");
        });
        assertEquals(loaded.batches().visible(), disabled.batches().visible());
        assertEquals(1, calls.get());
    }

    @Test public void countPreferenceRoundTripRetainsEightTrackSelectionWhileShowingThree() throws Exception {
        var store = new RecommendationSnapshots(temp.newFolder());
        var batches = new RecommendationBatches(8);
        batches.update(tracks(0, 24));
        batches.setTrackCount(3);
        store.save("root", "playlist", new RecommendationSnapshots.Snapshot(batches.save(), 0, false, true));
        var saved = store.load("root", "playlist", Map.of());
        assertEquals(3, saved.batches().trackCount());
        var reopened = new RecommendationBatches(3);
        reopened.restore(saved.batches());
        assertEquals(tracks(0, 3), reopened.visible());
        reopened.setTrackCount(8);
        assertEquals(tracks(0, 8), reopened.visible());
    }

    @Test public void cleanedMusicPresentationSurvivesPersistenceAndQualityRecheckOnNarrativeNamedUploader() throws Exception {
        var directory = temp.newFolder();
        var batches = new RecommendationBatches();
        var music = OnlineRecommender.normalize(new OnlineTrack(
                "https://www.youtube.com/watch?v=AAAAAAAAAAA", "Tomorrow (Official Music Video)", "Weekend Vlogs", 200));
        batches.update(List.of(music));
        new RecommendationSnapshots(directory).save("root", "playlist",
                new RecommendationSnapshots.Snapshot(batches.save(), 0, false, true));
        var saved = new RecommendationSnapshots(directory).load("root", "playlist", Map.of());
        var reopened = new RecommendationBatches();
        reopened.restoreKeepingHistory(saved.batches());
        assertEquals(List.of(music), reopened.visible());
        assertEquals("Tomorrow", reopened.visible().get(0).title());
    }
}
