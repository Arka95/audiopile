package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.TrackBlacklist;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
/** Reconciles provider membership and portable stores without a downloader or local-file effects. */
public final class RemoteStoreRefresh {
    public record Report(int refreshed, int incomplete, int failed) {}

    public interface IExport {
        void save(IPlaylistStore store) throws IOException;
    }

    private final IPlaylistStore store;
    private final IPlaylistImporter importer;
    private final TrackBlacklist blacklist;
    private final ICancellation cancellation;
    private final IExport export;

    public RemoteStoreRefresh(IPlaylistStore store, IPlaylistImporter importer, TrackBlacklist blacklist,
                                ICancellation cancellation, IExport export) {
        this.store = store;
        this.importer = importer;
        this.blacklist = blacklist;
        this.cancellation = cancellation;
        this.export = export;
    }

    /** Visit the reconciled store once, isolating provider failures from successful snapshots.
     * Invalid or unavailable provider responses leave that playlist untouched; storage failures stop the run.
     */
    public Report run() throws Exception {
        int refreshed = 0;
        int incomplete = 0;
        int failed = 0;
        for (StoredPlaylist playlist : store.playlists()) {
            cancellation.check();
            ProviderPlaylist remote;
            try {
                PlaylistLink source = importer.canonical(new PlaylistLink(playlist.url()));
                remote = importer.importPlaylist(source, cancellation);
                if (remote == null || !source.equals(remote.source())) {
                    throw new IllegalArgumentException("The provider returned a different playlist.");
                }
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception unavailable) {
                cancellation.check();
                failed++;
                continue;
            }
            cancellation.check();
            replace(playlist, remote);
            refreshed++;
            if (!remote.countVerified()) incomplete++;
        }
        return new Report(refreshed, incomplete, failed);
    }

    /** Commit provider order and metadata, pruning absent occurrences only for complete snapshots.
     * Export failures restore the prior database/CSV membership so a later union cannot revive stale rows.
     */
    private void replace(StoredPlaylist original, ProviderPlaylist remote) throws IOException {
        List<StoredTrack> previous = store.tracks(original.url());
        List<StoredTrack> updated = reconcile(original.url(), previous, remote);
        StoredPlaylist playlist = new StoredPlaylist(original.url(), remote.name(), original.documentUri(),
                remote.countVerified(), remote.expectedCount(), System.currentTimeMillis(),
                original.type(), original.lastSyncedAt());
        store.replacePlaylist(playlist, updated);
        try {
            export.save(store);
        } catch (IOException | RuntimeException failure) {
            try {
                store.replacePlaylist(original, previous);
                export.save(store);
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    private List<StoredTrack> reconcile(String url, List<StoredTrack> previous, ProviderPlaylist remote) {
        Map<String, ArrayDeque<StoredTrack>> occurrences = new HashMap<>();
        for (StoredTrack stored : previous) {
            occurrences.computeIfAbsent(stored.track().identity(), ignored -> new ArrayDeque<>()).add(stored);
        }
        Map<String, Integer> counts = new HashMap<>();
        List<StoredTrack> result = new ArrayList<>();
        Set<String> retained = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (StoredTrack stored : previous) keys.add(stored.key());
        int position = 0;
        for (ProviderTrack track : remote.tracks()) {
            int occurrence = counts.merge(track.identity(), 1, Integer::sum);
            if (blacklist.contains(track)) continue;
            ArrayDeque<StoredTrack> matches = occurrences.get(track.identity());
            StoredTrack existing = matches == null ? null : matches.pollFirst();
            ProviderTrack ordered = position(track, ++position);
            StoredTrack reconciled = existing == null
                    ? StoredTrack.pending(newKey(url, track, occurrence, keys), url, ordered)
                    : metadata(existing, ordered);
            result.add(reconciled);
            retained.add(reconciled.key());
        }
        if (!remote.countVerified()) {
            for (StoredTrack stored : previous) {
                if (!retained.contains(stored.key()) && !blacklist.contains(stored.track())) {
                    result.add(metadata(stored, position(stored.track(), ++position)));
                }
            }
        }
        return List.copyOf(result);
    }

    private static String newKey(String url, ProviderTrack track, int occurrence, Set<String> keys) {
        String base = StableIds.hash(url + "\n" + track.identity()) + ":" + occurrence;
        String key = base;
        int suffix = 0;
        while (!keys.add(key)) key = base + ":" + ++suffix;
        return key;
    }

    private static ProviderTrack position(ProviderTrack track, int position) {
        return new ProviderTrack(track.trackId(), track.title(), track.artist(), track.album(),
                position, track.durationSeconds(), track.trackUrl(), track.coverArtUrl(), track.playlistCoverArtUrl());
    }

    private static StoredTrack metadata(StoredTrack stored, ProviderTrack track) {
        ProviderTrack coverArt = track.withCoverArt(
                track.coverArtUrl().isBlank() ? stored.track().coverArtUrl() : track.coverArtUrl(),
                track.playlistCoverArtUrl().isBlank()
                        ? stored.track().playlistCoverArtUrl() : track.playlistCoverArtUrl());
        return new StoredTrack(stored.key(), stored.playlistUrl(), coverArt, stored.youtubeUrl(), stored.localPath(),
                stored.status(), stored.errorCode(), stored.returnCode(), stored.attemptRunId(), stored.attempts(),
                stored.published(), stored.sourceProfile());
    }
}
