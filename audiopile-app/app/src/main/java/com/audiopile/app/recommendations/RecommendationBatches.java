package com.audiopile.app.recommendations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pages ranked online songs in batches of eight, never repeating a song already shown. */
public final class RecommendationBatches {
    public static final int BATCH_SIZE = 8;
    private static final int ARTIST_CAP = 2;
    private final Set<String> seen = new HashSet<>();
    private List<OnlineSong> visible = List.of();
    private List<OnlineSong> ranked = List.of();

    public void reset() {
        seen.clear();
        visible = List.of();
        ranked = List.of();
    }

    /** Replace the ranked pool, keep still-eligible visible songs and fill any empty slots.
     * Added or newly owned songs drop out because they are absent from the new ranking.
     */
    public void update(List<OnlineSong> candidates) {
        ranked = List.copyOf(candidates);
        Set<String> eligible = new HashSet<>();
        for (OnlineSong song : ranked) eligible.add(song.url());
        List<OnlineSong> retained = new ArrayList<>();
        for (OnlineSong song : visible) if (eligible.contains(song.url())) retained.add(song);
        fill(retained);
    }

    public void next() { fill(new ArrayList<>()); }
    public List<OnlineSong> visible() { return visible; }
    public boolean hasMore() { return ranked.stream().anyMatch(song -> !seen.contains(song.url())); }

    private void fill(List<OnlineSong> batch) {
        Map<String, Integer> artistCounts = new HashMap<>();
        for (OnlineSong song : batch) {
            for (String artist : OnlineRecommender.artists(song.artist())) artistCounts.merge(artist, 1, Integer::sum);
        }
        // Prefer artist diversity; fill remaining slots when alternatives are exhausted.
        for (int cap : new int[]{ARTIST_CAP, Integer.MAX_VALUE}) {
            for (OnlineSong song : ranked) {
                if (batch.size() == BATCH_SIZE) break;
                Set<String> artists = OnlineRecommender.artists(song.artist());
                if (seen.contains(song.url())
                        || artists.stream().anyMatch(a -> artistCounts.getOrDefault(a, 0) >= cap)) continue;
                batch.add(song);
                seen.add(song.url());
                for (String artist : artists) artistCounts.merge(artist, 1, Integer::sum);
            }
        }
        visible = List.copyOf(batch);
    }
}
