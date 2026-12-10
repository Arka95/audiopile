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
    private static List<OnlineSong> songs(int count) {
        List<OnlineSong> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(new OnlineSong("u" + i, "Song " + i, "Artist " + i, 200));
        return result;
    }

    @Test public void refreshShowsUnseenSongsUntilExhausted() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(songs(20));
        Set<String> shown = new HashSet<>();
        batches.visible().forEach(song -> shown.add(song.url()));
        assertEquals(8, batches.visible().size());

        batches.next();
        batches.visible().forEach(song -> assertTrue(shown.add(song.url())));
        batches.next();
        assertEquals(4, batches.visible().size());
        assertFalse(batches.hasMore());
    }

    @Test public void updateKeepsVisibleSongsAndAddsNewPoolSongsOnRefresh() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(songs(8));
        assertFalse(batches.hasMore());

        List<OnlineSong> larger = songs(16);
        batches.update(larger);
        assertEquals(songs(8), batches.visible());
        batches.next();
        assertEquals(larger.subList(8, 16), batches.visible());
    }

    @Test public void capsOneArtistPerBatchWhenAlternativesExist() {
        List<OnlineSong> pool = new ArrayList<>();
        for (int i = 0; i < 5; i++) pool.add(new OnlineSong("same" + i, "S" + i, "Same", 200));
        pool.addAll(songs(10));
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(pool);

        long same = batches.visible().stream().filter(song -> song.artist().equals("Same")).count();
        assertEquals(2, same);
    }

    @Test public void fetchedRefreshDoesNotDiscardTheFirstNewBatch() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(songs(8));
        batches.update(songs(16).subList(8, 16), true);
        assertEquals(songs(16).subList(8, 16), batches.visible());
    }

    @Test public void alternateUploadDoesNotRepeatAShownRecording() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(List.of(new OnlineSong("original", "Song", "Artist", 200)));
        batches.update(List.of(new OnlineSong("reupload", "Song", "Artist", 201)), true);
        assertTrue(batches.visible().isEmpty());
    }

    @Test public void updateDropsOwnedSongsWithoutRepeatingOldPages() {
        RecommendationBatches batches = new RecommendationBatches(8);
        batches.update(songs(20));
        batches.next();
        batches.update(songs(20).subList(10, 20));
        assertEquals(songs(20).subList(10, 18), batches.visible());
    }

    @Test public void dismissedRecordingDoesNotResurrectOnAsyncUpdateOrRefreshAndFillsTheGap() {
        var batches = new RecommendationBatches(8);
        batches.update(songs(20));
        OnlineSong dismissed = batches.visible().get(0);
        batches.dismiss(dismissed);
        assertEquals(8, batches.visible().size());
        assertFalse(batches.visible().contains(dismissed));
        batches.update(songs(20));
        assertFalse(batches.visible().contains(dismissed));
        batches.next();
        assertFalse(batches.visible().contains(dismissed));
        batches.update(List.of(new OnlineSong("alternate-upload", dismissed.title(), dismissed.artist(), 201)), true);
        assertTrue(batches.visible().isEmpty());
    }

    @Test public void dismissalsResetWithTheExistingPlaylistSessionHistory() {
        var batches = new RecommendationBatches(8);
        batches.update(songs(1));
        batches.dismiss(songs(1).get(0));
        assertTrue(batches.visible().isEmpty());
        batches.reset();
        batches.update(songs(1));
        assertEquals(songs(1), batches.visible());
    }

    @Test public void savedPoolRetainsVisibleRowsAfterPagingBeyondItsBound() {
        var batches = new RecommendationBatches(8);
        batches.update(songs(400));
        for (int page = 0; page < 35; page++) batches.next();
        List<OnlineSong> expected = batches.visible();
        var reopened = new RecommendationBatches(8);
        reopened.restore(batches.save());
        reopened.update(reopened.pool());
        assertEquals(expected, reopened.visible());
        assertTrue(reopened.pool().size() <= 256);
    }

    @Test public void dismissalBetweenReadAndAsyncRestoreCannotResurrectTheRecording() {
        var batches = new RecommendationBatches(8);
        batches.update(songs(20));
        var previouslyRead = batches.save();
        OnlineSong dismissed = batches.visible().get(0);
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
        batches.update(songs(12));
        OnlineSong pending = batches.visible().get(0);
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
        batches.update(songs(24));
        var delayedRead = batches.save();
        batches.next();
        var explicitlyRefreshed = batches.visible();
        assertFalse(batches.restoreIfCurrent(delayedRead, 10, 11));
        assertEquals(songs(24).subList(8, 16), batches.visible());
        assertEquals(explicitlyRefreshed, batches.visible());
        assertTrue(batches.restoreIfCurrent(batches.save(), 11, 11));
        assertEquals(explicitlyRefreshed, batches.visible());
    }

    @Test public void defaultFiveAndThreeFiveEightResizeUseKnownOrderAndPersistTheHiddenTail() {
        var batches = new RecommendationBatches();
        batches.update(songs(20));
        assertEquals(songs(5), batches.visible());
        batches.setSongCount(8);
        assertEquals(songs(8), batches.visible());
        batches.setSongCount(3);
        assertEquals(songs(3), batches.visible());
        var reopened = new RecommendationBatches(3);
        reopened.restore(batches.save());
        assertEquals(songs(3), reopened.visible());
        reopened.setSongCount(5);
        assertEquals(songs(5), reopened.visible());
        reopened.setSongCount(8);
        assertEquals(songs(8), reopened.visible());
    }

    @Test public void countThreePagesOnlyActuallyShownSongsAndRejectsInvalidCounts() {
        var batches = new RecommendationBatches(3);
        batches.update(songs(20));
        batches.next();
        assertEquals(songs(20).subList(3, 6), batches.visible());
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> batches.setSongCount(2));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> new RecommendationBatches(9));
        assertEquals(songs(20).subList(3, 6), batches.visible());
    }

    @Test public void restoredLegacyPoolDropsNonmusicBeforeDisplayAndKeepsValidOrderWithoutProviderWork() {
        var invalid = new OnlineSong("vlog", "Sorry everyone, I cannot do this anymore", "Weekend Vlogs", 200);
        var valid = songs(8);
        var oldVisible = List.of(valid.get(0), invalid, valid.get(1), valid.get(2), valid.get(3));
        var oldPool = new ArrayList<>(oldVisible);
        oldPool.addAll(valid.subList(4, 8));
        var saved = new RecommendationBatches.Saved(oldVisible, oldPool,
                oldVisible.stream().map(OnlineRecommender::recordingKey).toList(), List.of(), 5);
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
