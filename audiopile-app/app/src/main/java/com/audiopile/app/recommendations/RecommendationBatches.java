package com.audiopile.app.recommendations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistEntry;

/** Pages a configurable number of ranked songs while retaining the last selection's hidden ordered tail. */
public final class RecommendationBatches {
    private static final int ARTIST_CAP = 2;
    private static final int HISTORY_LIMIT = 2048;
    private static final int POOL_LIMIT = 256;
    public record Saved(List<OnlineSong> visible, List<OnlineSong> ranked,
                        List<String> seen, List<String> dismissed, int songCount) {
        public Saved {
            visible = List.copyOf(visible);
            ranked = List.copyOf(ranked);
            seen = List.copyOf(seen);
            dismissed = List.copyOf(dismissed);
            new RecommendationSettings(true, songCount);
        }
    }
    private int songCount;
    private final Set<String> seen = new LinkedHashSet<>();
    private final Set<String> dismissed = new LinkedHashSet<>();
    private List<OnlineSong> visible = List.of();
    private List<OnlineSong> ranked = List.of();

    public RecommendationBatches() { this(RecommendationSettings.DEFAULT_COUNT); }
    public RecommendationBatches(int songCount) {
        this.songCount = new RecommendationSettings(true, songCount).songCount();
    }

    /** Resize from the same selected order and known pool; shrinking never discards the saved tail. */
    public void setSongCount(int count) {
        songCount = new RecommendationSettings(true, count).songCount();
        fill(new ArrayList<>(visible));
    }

    public void reset() {
        seen.clear();
        dismissed.clear();
        visible = List.of();
        ranked = List.of();
    }

    /** Capture only bounded recommendation metadata and history, never playback or queued-job state. */
    public Saved save() {
        List<OnlineSong> pool = new ArrayList<>(visible);
        ranked.stream().filter(song -> !seen.contains(identity(song)))
                .limit(POOL_LIMIT - visible.size()).forEach(pool::add);
        return new Saved(visible, pool, List.copyOf(seen), List.copyOf(dismissed), songCount);
    }

    /** Restore the exact previous order, excluding persisted dismissals without advancing the batch. */
    public void restore(Saved saved) {
        reset();
        saved.seen().forEach(value -> remember(seen, value));
        saved.dismissed().forEach(value -> remember(dismissed, value));
        ranked = saved.ranked().stream().filter(song -> OnlineRecommender.normalize(song) != null)
                .filter(song -> !dismissed.contains(identity(song)))
                .limit(POOL_LIMIT).toList();
        visible = saved.visible().stream().filter(song -> OnlineRecommender.normalize(song) != null)
                .filter(song -> !dismissed.contains(identity(song)))
                .limit(RecommendationSettings.MAX_COUNT).toList();
        visible.forEach(song -> remember(seen, identity(song)));
    }

    /** Accept an asynchronous result without losing dismissals made while it was loading. */
    public void restoreKeepingHistory(Saved saved) {
        List<OnlineSong> current = visible;
        Set<String> allSeen = new LinkedHashSet<>(seen);
        allSeen.addAll(saved.seen());
        Set<String> allDismissed = new LinkedHashSet<>(dismissed);
        allDismissed.addAll(saved.dismissed());
        restore(new Saved(saved.visible(), saved.ranked(), List.copyOf(allSeen), List.copyOf(allDismissed), songCount));
        Set<String> eligible = new HashSet<>();
        ranked.forEach(song -> eligible.add(song.url()));
        List<OnlineSong> retained = new ArrayList<>(visible);
        Set<String> retainedIdentities = new HashSet<>();
        retained.forEach(song -> retainedIdentities.add(identity(song)));
        for (OnlineSong song : current) {
            if (retained.size() >= songCount) break;
            if (eligible.contains(song.url()) && !dismissed.contains(identity(song))
                    && retainedIdentities.add(identity(song))) retained.add(song);
        }
        fill(retained);
    }

    public List<OnlineSong> pool() { return ranked; }

    /** Reject a delayed local read when a newer visible batch has already been selected. */
    public boolean restoreIfCurrent(Saved saved, long savedRevision, long visibleRevision) {
        if (savedRevision < visibleRevision) return false;
        restoreKeepingHistory(saved);
        return true;
    }

    /** Prune confirmed ownership while retaining queued additions, which may still fail and need retry. */
    public void pruneOwned(List<PlaylistEntry> playlist, List<LibraryTrack> library,
            Set<String> added, Set<String> pending) {
        Set<String> completed = new HashSet<>(added);
        completed.removeAll(pending);
        update(OnlineRecommender.unowned(ranked, playlist, library, completed));
    }

    /** Replace the ranked pool, keep still-eligible visible songs and fill any empty slots.
     * Added or newly owned songs drop out because they are absent from the new ranking.
     */
    public void update(List<OnlineSong> candidates) {
        update(candidates, false);
    }

    /** Install a fetched ranking and optionally advance once, without marking a discarded batch seen. */
    public void update(List<OnlineSong> candidates, boolean advance) {
        ranked = candidates.stream().filter(song -> OnlineRecommender.normalize(song) != null)
                .filter(song -> !dismissed.contains(identity(song))).toList();
        if (advance) {
            next();
            return;
        }
        Set<String> eligible = new HashSet<>();
        for (OnlineSong song : ranked) eligible.add(song.url());
        List<OnlineSong> retained = new ArrayList<>();
        for (OnlineSong song : visible) if (eligible.contains(song.url())) retained.add(song);
        fill(retained);
    }

    public void next() { fill(new ArrayList<>()); }
    public List<OnlineSong> visible() { return visible.subList(0, Math.min(songCount, visible.size())); }
    public boolean hasMore() { return ranked.stream().anyMatch(song -> !seen.contains(identity(song))); }

    /** Dismiss one recording for this playlist's saved history, leaving jobs and audio untouched. */
    public void dismiss(OnlineSong song) {
        String identity = identity(song);
        remember(dismissed, identity);
        remember(seen, identity);
        ranked = ranked.stream().filter(candidate -> !identity(candidate).equals(identity)).toList();
        List<OnlineSong> retained = new ArrayList<>();
        for (OnlineSong visibleSong : visible) {
            if (!identity(visibleSong).equals(identity)) retained.add(visibleSong);
        }
        fill(retained);
    }

    private void fill(List<OnlineSong> batch) {
        Map<String, Integer> artistCounts = new HashMap<>();
        for (OnlineSong song : batch) {
            for (String artist : OnlineRecommender.artists(song.artist())) artistCounts.merge(artist, 1, Integer::sum);
        }
        // Prefer artist diversity; fill remaining slots when alternatives are exhausted.
        for (int cap : new int[]{ARTIST_CAP, Integer.MAX_VALUE}) {
            for (OnlineSong song : ranked) {
                if (batch.size() >= songCount) break;
                Set<String> artists = OnlineRecommender.artists(song.artist());
                if (seen.contains(identity(song))
                        || artists.stream().anyMatch(a -> artistCounts.getOrDefault(a, 0) >= cap)) continue;
                batch.add(song);
                remember(seen, identity(song));
                for (String artist : artists) artistCounts.merge(artist, 1, Integer::sum);
            }
        }
        visible = List.copyOf(batch);
    }

    private static String identity(OnlineSong song) {
        return OnlineRecommender.recordingKey(song);
    }

    private static void remember(Set<String> history, String value) {
        history.add(value);
        while (history.size() > HISTORY_LIMIT) history.remove(history.iterator().next());
    }
}
