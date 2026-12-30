package com.audiopile.app.recommendations;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class RecommendationBatchesTest {
    private static List<OnlineTrack> tracks(int count) {
        List<OnlineTrack> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(new OnlineTrack("u" + i, "Song " + i, "Artist " + i, 200));
        return result;
    }

    @Test public void refreshShowsUnseenTracksUntilExhausted() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(tracks(20));
        Set<String> shown = new HashSet<>();
        batches.visible().forEach(track -> shown.add(track.url()));
        assertEquals(8, batches.visible().size());

        batches.next();
        batches.visible().forEach(track -> assertTrue(shown.add(track.url())));
        batches.next();
        assertEquals(4, batches.visible().size());
        assertFalse(batches.hasMore());
    }

    @Test public void updateKeepsVisibleTracksAndAddsNewPoolTracksOnRefresh() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(tracks(8));
        assertFalse(batches.hasMore());

        List<OnlineTrack> larger = tracks(16);
        batches.update(larger);
        assertEquals(tracks(8), batches.visible());
        batches.next();
        assertEquals(larger.subList(8, 16), batches.visible());
    }

    @Test public void capsOneArtistPerBatchWhenAlternativesExist() {
        List<OnlineTrack> pool = new ArrayList<>();
        for (int i = 0; i < 5; i++) pool.add(new OnlineTrack("same" + i, "S" + i, "Same", 200));
        pool.addAll(tracks(10));
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(pool);

        long same = batches.visible().stream().filter(track -> track.artist().equals("Same")).count();
        assertEquals(2, same);
    }

    @Test public void fetchedRefreshDoesNotDiscardTheFirstNewBatch() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(tracks(8));
        batches.update(tracks(16).subList(8, 16), true);
        assertEquals(tracks(16).subList(8, 16), batches.visible());
    }

    @Test public void alternateUploadDoesNotRepeatAShownTrack() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(List.of(new OnlineTrack("original", "Song", "Artist", 200)));
        batches.update(List.of(new OnlineTrack("reupload", "Song", "Artist", 201)), true);
        assertTrue(batches.visible().isEmpty());
    }

    @Test public void updateDropsOwnedTracksWithoutRepeatingOldPages() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(tracks(20));
        batches.next();
        batches.update(tracks(20).subList(10, 20));
        assertEquals(tracks(20).subList(10, 18), batches.visible());
    }

    @Test public void dismissedTrackDoesNotResurrectOnAsyncUpdateOrRefreshAndFillsTheGap() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(20));
        OnlineTrack dismissed = batches.visible().get(0);
        batches.dismiss(dismissed);
        assertEquals(8, batches.visible().size());
        assertFalse(batches.visible().contains(dismissed));
        batches.update(tracks(20));
        assertFalse(batches.visible().contains(dismissed));
        batches.next();
        assertFalse(batches.visible().contains(dismissed));
        batches.update(List.of(new OnlineTrack("alternate-upload", dismissed.title(), dismissed.artist(), 201)), true);
        assertTrue(batches.visible().isEmpty());
    }

    @Test public void dismissalsResetWithTheExistingPlaylistSessionHistory() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(1));
        batches.dismiss(tracks(1).get(0));
        assertTrue(batches.visible().isEmpty());
        batches.reset();
        batches.update(tracks(1));
        assertEquals(tracks(1), batches.visible());
    }

    @Test public void savedPoolRetainsVisibleRowsAfterPagingBeyondItsBound() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(400));
        for (int page = 0; page < 35; page++) batches.next();
        List<OnlineTrack> expected = batches.visible();
        var reopened = new RecommendationBatches(8);
        reopened.restore(batches.save());
        reopened.update(reopened.pool());
        assertEquals(expected, reopened.visible());
        assertTrue(reopened.pool().size() <= 256);
    }

    @Test public void dismissalBetweenReadAndAsyncRestoreCannotResurrectTheTrack() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(20));
        var previouslyRead = batches.save();
        OnlineTrack dismissed = batches.visible().get(0);
        batches.dismiss(dismissed);
        var afterDismissal = batches.visible();
        batches.restoreKeepingHistory(previouslyRead);
        assertEquals(afterDismissal, batches.visible());
        assertEquals(8, batches.visible().size());
        assertFalse(batches.visible().contains(dismissed));
        batches.next();
        assertFalse(batches.visible().contains(dismissed));
    }

    @Test public void pendingAndFailedAddsRemainRetryableButConfirmedOwnershipIsPruned() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(12));
        OnlineTrack pending = batches.visible().get(0);
        batches.pruneOwned(List.of(), List.of(), Set.of(pending.url()), Set.of(pending.url()));
        assertTrue(batches.visible().contains(pending));
        var reopened = new RecommendationBatches(8);
        reopened.restore(batches.save());
        reopened.pruneOwned(List.of(), List.of(), Set.of(), Set.of());
        assertTrue(reopened.visible().contains(pending));
        reopened.pruneOwned(List.of(), List.of(new com.audiopile.app.data.model.LibraryTrack(
                "../Music/permanent.m4a", "permanent.m4a", "permanent.m4a", pending.title(), pending.artist())),
                Set.of(), Set.of());
        assertFalse(reopened.visible().contains(pending));
        assertEquals(8, reopened.visible().size());
    }

    @Test public void delayedRestoreCannotUndoAnExplicitCachedRefresh() {
        var batches = new RecommendationBatches(8);
        batches.update(tracks(24));
        var delayedRead = batches.save();
        batches.next();
        var explicitlyRefreshed = batches.visible();
        assertFalse(batches.restoreIfCurrent(delayedRead, 10, 11));
        assertEquals(tracks(24).subList(8, 16), batches.visible());
        assertEquals(explicitlyRefreshed, batches.visible());
        assertTrue(batches.restoreIfCurrent(batches.save(), 11, 11));
        assertEquals(explicitlyRefreshed, batches.visible());
    }

    @Test public void defaultFiveAndThreeFiveEightResizeUseKnownOrderAndPersistTheHiddenTail() {
        var batches = new RecommendationBatches();
        batches.update(tracks(20));
        assertEquals(tracks(5), batches.visible());
        batches.setTrackCount(8);
        assertEquals(tracks(8), batches.visible());
        batches.setTrackCount(3);
        assertEquals(tracks(3), batches.visible());
        var reopened = new RecommendationBatches(3);
        reopened.restore(batches.save());
        assertEquals(tracks(3), reopened.visible());
        reopened.setTrackCount(5);
        assertEquals(tracks(5), reopened.visible());
        reopened.setTrackCount(8);
        assertEquals(tracks(8), reopened.visible());
    }

    @Test public void countThreePagesOnlyActuallyShownTracksAndRejectsInvalidCounts() {
        var batches = new RecommendationBatches(3);
        batches.update(tracks(20));
        batches.next();
        assertEquals(tracks(20).subList(3, 6), batches.visible());
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> batches.setTrackCount(2));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> new RecommendationBatches(9));
        assertEquals(tracks(20).subList(3, 6), batches.visible());
    }

    @Test public void restoredLegacyPoolDropsNonmusicBeforeDisplayAndKeepsValidOrderWithoutProviderWork() {
        var invalid = new OnlineTrack("vlog", "Sorry everyone, I cannot do this anymore", "Weekend Vlogs", 200);
        var valid = tracks(8);
        var oldVisible = List.of(valid.get(0), invalid, valid.get(1), valid.get(2), valid.get(3));
        var oldPool = new ArrayList<>(oldVisible);
        oldPool.addAll(valid.subList(4, 8));
        var saved = new RecommendationBatches.Saved(oldVisible, oldPool,
                oldVisible.stream().map(OnlineRecommender::trackKey).toList(), List.of(), 5);
        var reopened = new RecommendationBatches();
        reopened.restoreKeepingHistory(saved);
        assertEquals(valid.subList(0, 5), reopened.visible());
        assertFalse(reopened.pool().contains(invalid));
        assertFalse(reopened.save().visible().contains(invalid));
        var restoredAgain = new RecommendationBatches();
        restoredAgain.restoreKeepingHistory(reopened.save());
        assertEquals(reopened.visible(), restoredAgain.visible());
    }
}
