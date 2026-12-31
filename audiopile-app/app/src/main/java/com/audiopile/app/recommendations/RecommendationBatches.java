package com.audiopile.app.recommendations;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

/** Pages a configurable number of ranked tracks while retaining the last selection's hidden ordered tail. */
public final class RecommendationBatches {
    private static final int ARTIST_CAP = 2;
    private static final int HISTORY_LIMIT = 2048;
    private static final int POOL_LIMIT = 256;
    public record Saved(List<OnlineTrack> visible, List<OnlineTrack> ranked,
                        List<String> seen, List<String> dismissed, int trackCount) {
        public Saved {
            visible = List.copyOf(visible);
            ranked = List.copyOf(ranked);
            seen = List.copyOf(seen);
            dismissed = List.copyOf(dismissed);
            new RecommendationSettings(true, trackCount);
        }
    }
    private int trackCount;
    private final Set<String> seen = new LinkedHashSet<>();
    private final Set<String> dismissed = new LinkedHashSet<>();
    private List<OnlineTrack> visible = List.of();
    private List<OnlineTrack> ranked = List.of();

    public RecommendationBatches() { this(RecommendationSettings.DEFAULT_COUNT); }
    public RecommendationBatches(int trackCount) {
        this.trackCount = new RecommendationSettings(true, trackCount).trackCount();
    }

    /** Resize from the same selected order and known pool; shrinking never discards the saved tail. */
    public void setTrackCount(int count) {
        trackCount = new RecommendationSettings(true, count).trackCount();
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
        List<OnlineTrack> pool = new ArrayList<>(visible);
        ranked.stream().filter(track -> !seen.contains(identity(track)))
                .limit(POOL_LIMIT - visible.size()).forEach(pool::add);
        return new Saved(visible, pool, List.copyOf(seen), List.copyOf(dismissed), trackCount);
    }

    /** Restore the exact previous order, excluding persisted dismissals without advancing the batch. */
    public void restore(Saved saved) {
        reset();
        saved.seen().forEach(value -> remember(seen, value));
        saved.dismissed().forEach(value -> remember(dismissed, value));
        ranked = saved.ranked().stream().filter(track -> OnlineRecommender.normalize(track) != null)
                .filter(track -> !dismissed.contains(identity(track)))
                .limit(POOL_LIMIT).toList();
        visible = saved.visible().stream().filter(track -> OnlineRecommender.normalize(track) != null)
                .filter(track -> !dismissed.contains(identity(track)))
                .limit(RecommendationSettings.MAX_COUNT).toList();
        visible.forEach(track -> remember(seen, identity(track)));
    }

    /** Accept an asynchronous result without losing dismissals made while it was loading. */
    public void restoreKeepingHistory(Saved saved) {
        List<OnlineTrack> current = visible;
        Set<String> allSeen = new LinkedHashSet<>(seen);
        allSeen.addAll(saved.seen());
        Set<String> allDismissed = new LinkedHashSet<>(dismissed);
        allDismissed.addAll(saved.dismissed());
        restore(new Saved(saved.visible(), saved.ranked(), List.copyOf(allSeen), List.copyOf(allDismissed), trackCount));
        Set<String> eligible = new HashSet<>();
        ranked.forEach(track -> eligible.add(track.url()));
        List<OnlineTrack> retained = new ArrayList<>(visible);
        Set<String> retainedIdentities = new HashSet<>();
        retained.forEach(track -> retainedIdentities.add(identity(track)));
        for (OnlineTrack track : current) {
            if (retained.size() >= trackCount) break;
            if (eligible.contains(track.url()) && !dismissed.contains(identity(track))
                    && retainedIdentities.add(identity(track))) retained.add(track);
        }
        fill(retained);
    }

    public List<OnlineTrack> pool() { return ranked; }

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

    /** Replace the ranked pool, keep still-eligible visible tracks and fill any empty slots.
     * Added or newly owned tracks drop out because they are absent from the new ranking.
     */
    public void update(List<OnlineTrack> candidates) {
        update(candidates, false);
    }

    /** Install a fetched ranking and optionally advance once, without marking a discarded batch seen. */
    public void update(List<OnlineTrack> candidates, boolean advance) {
        ranked = candidates.stream().filter(track -> OnlineRecommender.normalize(track) != null)
                .filter(track -> !dismissed.contains(identity(track))).toList();
        if (advance) {
            next();
            return;
        }
        Set<String> eligible = new HashSet<>();
        for (OnlineTrack track : ranked) eligible.add(track.url());
        List<OnlineTrack> retained = new ArrayList<>();
        for (OnlineTrack track : visible) if (eligible.contains(track.url())) retained.add(track);
        fill(retained);
    }

    public void next() { fill(new ArrayList<>()); }
    public List<OnlineTrack> visible() { return visible.subList(0, Math.min(trackCount, visible.size())); }
    public boolean hasMore() { return ranked.stream().anyMatch(track -> !seen.contains(identity(track))); }

    /** Dismiss one track for this playlist's saved history, leaving jobs and audio untouched. */
    public void dismiss(OnlineTrack track) {
        String identity = identity(track);
        remember(dismissed, identity);
        remember(seen, identity);
        ranked = ranked.stream().filter(candidate -> !identity(candidate).equals(identity)).toList();
        List<OnlineTrack> retained = new ArrayList<>();
        for (OnlineTrack visibleTrack : visible) {
            if (!identity(visibleTrack).equals(identity)) retained.add(visibleTrack);
        }
        fill(retained);
    }

    private void fill(List<OnlineTrack> batch) {
        Map<String, Integer> artistCounts = new HashMap<>();
        for (OnlineTrack track : batch) {
            for (String artist : OnlineRecommender.artists(track.artist())) artistCounts.merge(artist, 1, Integer::sum);
        }
        // Prefer artist diversity; fill remaining slots when alternatives are exhausted.
        for (int cap : new int[]{ARTIST_CAP, Integer.MAX_VALUE}) {
            for (OnlineTrack track : ranked) {
                if (batch.size() >= trackCount) break;
                Set<String> artists = OnlineRecommender.artists(track.artist());
                if (seen.contains(identity(track))
                        || artists.stream().anyMatch(a -> artistCounts.getOrDefault(a, 0) >= cap)) continue;
                batch.add(track);
                remember(seen, identity(track));
                for (String artist : artists) artistCounts.merge(artist, 1, Integer::sum);
            }
        }
        visible = List.copyOf(batch);
    }

    private static String identity(OnlineTrack track) {
        return OnlineRecommender.trackKey(track);
    }

    private static void remember(Set<String> history, String value) {
        history.add(value);
        while (history.size() > HISTORY_LIMIT) history.remove(history.iterator().next());
    }
}
