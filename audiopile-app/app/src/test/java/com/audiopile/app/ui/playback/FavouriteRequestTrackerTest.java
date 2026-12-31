package com.audiopile.app.ui.playback;

import org.junit.Test;

import static org.junit.Assert.*;

/** Exercises stale-result rejection and retry behavior without a player or storage provider. */
public final class FavouriteRequestTrackerTest {
    @Test public void oldResultsCannotReplaceANewerSelectionEvenWhenReturningToTheSameTrack() {
        FavouriteRequestTracker tracker = new FavouriteRequestTracker();
        tracker.select("root", "first");
        var old = tracker.beginLookup(0);
        tracker.select("root", "second");
        tracker.beginLookup(1);
        tracker.select("root", "first");
        var latest = tracker.beginLookup(2);

        assertFalse(tracker.complete(old));
        assertTrue(tracker.complete(latest));
        assertNull(tracker.beginLookup(3));
    }

    @Test public void failedLookupRetriesAfterDelayAndExplicitRefreshRetriesImmediately() {
        FavouriteRequestTracker tracker = new FavouriteRequestTracker();
        tracker.select("root", "song");
        var first = tracker.beginLookup(100);
        assertTrue(tracker.fail(first, 200, 5_000));
        assertNull(tracker.beginLookup(5_199));
        var retry = tracker.beginLookup(5_200);
        assertNotNull(retry);
        assertTrue(tracker.fail(retry, 5_200, 5_000));

        assertTrue(tracker.refresh("root", "song"));
        assertNotNull(tracker.beginLookup(5_201));
    }

    @Test public void toggleSupersedesAnOlderLookupAndKeepsOtherRootsSeparate() {
        FavouriteRequestTracker tracker = new FavouriteRequestTracker();
        tracker.select("one", "song");
        var lookup = tracker.beginLookup(0);
        assertNull(tracker.beginToggle("other", "song"));
        var toggle = tracker.beginToggle("one", "song");

        assertFalse(tracker.complete(lookup));
        assertNull(tracker.beginLookup(1));
        assertTrue(tracker.complete(toggle));
        tracker.select("other", "song");
        assertNotNull(tracker.beginLookup(2));
    }
}
