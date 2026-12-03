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
        RecommendationBatches batches = new RecommendationBatches();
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
        RecommendationBatches batches = new RecommendationBatches();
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
        RecommendationBatches batches = new RecommendationBatches();
        batches.update(pool);

        long same = batches.visible().stream().filter(song -> song.artist().equals("Same")).count();
        assertEquals(2, same);
    }
}
