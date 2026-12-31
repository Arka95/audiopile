package com.audiopile.app.recommendations;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Fetches screen-scoped seed metadata and ranks it only after a readable library exclusion scan. */
public final class PlaylistRecommendationLoader {
    public interface ILibrarySource {
        List<LibraryTrack> load() throws Exception;
    }

    public record Result(List<OnlineTrack> tracks, boolean partial) {
        public Result { tracks = List.copyOf(tracks); }
    }

    private final IRelatedTracksSource source;
    private final ILibrarySource library;
    private final ExecutorService network;
    private final Map<String, List<OnlineTrack>> cache = new ConcurrentHashMap<>();

    public PlaylistRecommendationLoader(IRelatedTracksSource source, ILibrarySource library, ExecutorService network) {
        this.source = source;
        this.library = library;
        this.network = network;
    }

    /** Fetch up to six seeds using the caller's bounded pool, preserving partial successes.
     * Missing library access and total provider failure propagate so owned tracks are never guessed absent.
     */
    public Result load(List<PlaylistEntry> entries, int round, Set<String> excluded) throws Exception {
        List<String> seeds = OnlineRecommender.seeds(entries, round);
        if (seeds.isEmpty()) return new Result(List.of(), false);
        List<LibraryTrack> owned = library.load();
        Map<String, Future<List<OnlineTrack>>> pending = new HashMap<>();
        for (String seed : seeds) {
            if (!cache.containsKey(seed)) pending.put(seed, network.submit(() -> source.related(seed)));
        }
        boolean partial = false;
        Exception failure = null;
        try {
            for (var entry : pending.entrySet()) {
                try {
                    cache.put(entry.getKey(), List.copyOf(entry.getValue().get()));
                } catch (ExecutionException unavailable) {
                    if (unavailable.getCause() instanceof InterruptedException interrupted) throw interrupted;
                    partial = true;
                    failure = unavailable;
                }
            }
        } finally {
            for (Future<?> task : pending.values()) if (!task.isDone()) task.cancel(true);
        }
        Set<String> active = new HashSet<>();
        for (PlaylistEntry entry : entries) {
            if (!entry.getTitle().isBlank()) active.add((entry.getArtist() + " " + entry.getTitle()).strip());
        }
        Map<String, List<OnlineTrack>> related = new HashMap<>();
        for (String seed : active) if (cache.containsKey(seed)) related.put(seed, cache.get(seed));
        if (failure != null && related.isEmpty()) throw failure;
        return new Result(OnlineRecommender.rank(related, entries, owned, excluded), partial);
    }
}
