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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
/**
 * Refreshes every stored playlist's membership and metadata from its provider, without downloading
 * Audio or touching local files. Each playlist is reconciled separately: provider failures are
 * counted and leave that playlist unchanged, successful snapshots replace the Store rows (keeping
 * downloaded Audio references), and the CSV Store writes each change through, with rollback on failure.
 *
 * <p>The saved playlists are open only while they are listed and while one playlist is replaced, so other jobs can use
 * them while a provider is read.
 */
public final class RemoteStoreRefresh {
    /** Result counts: playlists refreshed, refreshed ones whose provider snapshot was incomplete, and playlists that failed to load. */
    public record Report(int refreshed, int incomplete, int failed) {}

    /** The saved playlists and blacklist for one short step; closing lets other jobs use them again. */
    public interface ISaved extends AutoCloseable {
        /** The open Store. */
        IPlaylistStore store();
        /** The blacklist as it is now; it filters Tracks. */
        TrackBlacklist blacklist();
        @Override void close() throws IOException;
    }

    /** Opens the saved playlists as they are now, waiting while another job uses them. */
    @FunctionalInterface
    public interface IOpener { ISaved open() throws Exception; }

    private final IOpener saved;
    private final IPlaylistImporter importer;
    private final ICancellation cancellation;

    /** Keeps the services; nothing is opened until {@link #run}. */
    public RemoteStoreRefresh(IOpener saved, IPlaylistImporter importer, ICancellation cancellation) {
        this.saved = saved;
        this.importer = importer;
        this.cancellation = cancellation;
    }

    /**
     * Visits each stored playlist once: fetches it from the provider, verifies the response is for
     * the same playlist, then replaces the Store rows. A provider error or mismatched response only
     * counts as failed and leaves that playlist untouched, while cancellation and Store
     * failures stop the whole run. A playlist deleted while it was read is left out of the counts.
     * Returns the refreshed, incomplete and failed counts.
     */
    public Report run() throws Exception {
        int refreshed = 0;
        int incomplete = 0;
        int failed = 0;
        Map<String, List<String>> playlists = new LinkedHashMap<>();
        try (ISaved open = saved.open()) {
            for (StoredPlaylist playlist : open.store().playlists()) {
                playlists.put(playlist.url(), identities(open.store().tracks(playlist.url())));
            }
        }
        for (Map.Entry<String, List<String>> playlist : playlists.entrySet()) {
            cancellation.check();
            ProviderPlaylist remote;
            try {
                PlaylistLink source = importer.canonical(new PlaylistLink(playlist.getKey()));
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
            if (!replace(playlist.getKey(), playlist.getValue(), remote)) continue;
            refreshed++;
            if (!remote.countVerified()) incomplete++;
        }
        return new Report(refreshed, incomplete, failed);
    }

    /**
     * Replaces one playlist and its Tracks with the reconciled provider snapshot in a single Store call, which
     * restores the previous rows itself if a write fails. When another job changed the Tracks since they were listed,
     * that change is newer than the snapshot and is kept. Returns false when the playlist was deleted meanwhile.
     */
    private boolean replace(String url, List<String> listed, ProviderPlaylist remote) throws Exception {
        try (ISaved open = saved.open()) {
            StoredPlaylist original = open.store().playlist(url);
            if (original == null) return false;
            List<StoredTrack> previous = open.store().tracks(url);
            if (identities(previous).equals(listed)) replace(open, original, previous, remote);
            return true;
        }
    }

    /** Writes the reconciled Tracks with the provider's name and counts, keeping the local playlist and sync time. */
    private void replace(ISaved open, StoredPlaylist original, List<StoredTrack> previous, ProviderPlaylist remote)
            throws IOException {
        List<StoredTrack> updated = reconcile(original.url(), previous, remote, open.blacklist());
        StoredPlaylist playlist = new StoredPlaylist(original.url(), remote.name(), original.documentUri(),
                remote.countVerified(), remote.expectedCount(), System.currentTimeMillis(),
                original.type(), original.lastSyncedAt());
        open.store().replacePlaylist(playlist, updated);
    }

    /** Lists which Tracks a playlist holds, in order. */
    private static List<String> identities(List<StoredTrack> tracks) {
        return tracks.stream().map(track -> track.track().identity()).toList();
    }

    /**
     * Builds the new Track rows in provider order. Provider Tracks are matched to stored rows by
     * identity and occurrence (first stored occurrence first), keeping their Audio state and updating
     * metadata and position; unmatched ones become new pending rows with a collision-free key and
     * blacklisted ones are skipped. When the snapshot is not verified complete, stored rows missing
     * from it are kept after the provider's Tracks, so a partial read never deletes Tracks.
     */
    private static List<StoredTrack> reconcile(String url, List<StoredTrack> previous, ProviderPlaylist remote,
            TrackBlacklist blacklist) {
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

    /** Derives a stable key from playlist URL, identity and occurrence, appending a numeric suffix until it is unused in {@code keys}. */
    private static String newKey(String url, ProviderTrack track, int occurrence, Set<String> keys) {
        String base = StableIds.hash(url + "\n" + track.identity()) + ":" + occurrence;
        String key = base;
        int suffix = 0;
        while (!keys.add(key)) key = base + ":" + ++suffix;
        return key;
    }

    /** Copies a Track with a new playlist position, leaving every other field unchanged. */
    private static ProviderTrack position(ProviderTrack track, int position) {
        return track.withPosition(position);
    }

    /**
     * Applies fresh provider Track data to a stored row while keeping its Audio, status, attempt and
     * published state. Blank CoverArt URLs, album artist and genre from the provider fall back to the stored ones.
     */
    private static StoredTrack metadata(StoredTrack stored, ProviderTrack track) {
        return new StoredTrack(stored.key(), stored.playlistUrl(), track.withMissingFrom(stored.track()),
                stored.youtubeUrl(), stored.localPath(), stored.status(), stored.errorCode(), stored.returnCode(),
                stored.attemptRunId(), stored.attempts(), stored.published(), stored.sourceProfile());
    }
}
