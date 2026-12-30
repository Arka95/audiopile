package com.audiopile.core.store;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
/** Unions portable store additions with phone checkpoints without duplicating track occurrences. */
public final class StoreMerge {
    private StoreMerge() {}

    /** Merge sources by URL and tracks by identity plus occurrence, retaining downloaded checkpoints.
     * Explicit track exclusions win over both snapshots; missing CSV rows never imply deletion.
     */
    public static void merge(IPlaylistStore target, IPlaylistStore source, TrackBlacklist blacklist) throws IOException {
        Set<String> keys = new HashSet<>();
        for (StoredPlaylist playlist : target.playlists()) {
            for (StoredTrack track : target.tracks(playlist.url())) keys.add(track.key());
        }
        for (StoredPlaylist incoming : source.playlists()) {
            StoredPlaylist current = target.playlist(incoming.url());
            if (current == null) {
                target.putPlaylist(incoming);
            } else {
                StoredPlaylist newer = incoming.updatedAt() > current.updatedAt() ? incoming : current;
                target.putPlaylist(new StoredPlaylist(current.url(),
                        newer.name().isBlank() ? current.name() : newer.name(),
                        current.documentUri().isBlank() ? incoming.documentUri() : current.documentUri(),
                        newer.countVerified(), newer.expectedCount(), newer.updatedAt(), newer.type(),
                        Math.max(current.lastSyncedAt(), incoming.lastSyncedAt())));
            }
            mergeTracks(target, source.tracks(incoming.url()), incoming.url(), blacklist, keys);
        }
        for (StoredPlaylist playlist : target.playlists()) {
            for (StoredTrack track : target.tracks(playlist.url())) {
                if (blacklist.contains(track.track())) target.deleteTrack(track.key());
            }
        }
    }

    private static void mergeTracks(IPlaylistStore target, List<StoredTrack> incoming, String url,
                                   TrackBlacklist blacklist, Set<String> keys) throws IOException {
        Map<String, List<StoredTrack>> identities = new HashMap<>();
        for (StoredTrack track : target.tracks(url)) {
            identities.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        Map<String, Integer> seen = new HashMap<>();
        for (StoredTrack track : incoming) {
            if (blacklist.contains(track.track())) continue;
            int occurrence = seen.merge(track.track().identity(), 1, Integer::sum);
            List<StoredTrack> existing = identities.getOrDefault(track.track().identity(), List.of());
            if (occurrence > existing.size()) {
                if (!keys.add(track.key())) {
                    String key = StableIds.hash(url + "\n" + track.track().identity()) + ":" + occurrence;
                    while (!keys.add(key)) key += ":merged";
                    track = new StoredTrack(key, url, track.track(), track.youtubeUrl(), track.localPath(),
                            track.status(), track.errorCode(), track.returnCode(), track.attemptRunId(),
                            track.attempts(), track.published(), track.sourceProfile());
                }
                target.putTrack(track);
                continue;
            }
            StoredTrack current = existing.get(occurrence - 1);
            StoredTrack checkpoint = !StoredTrack.DOWNLOADED.equals(current.status())
                    && StoredTrack.DOWNLOADED.equals(track.status()) && !track.localPath().isBlank() ? track : current;
            StoredTrack merged = new StoredTrack(current.key(), url, current.withCoverArt(track.track()).track(),
                    checkpoint.youtubeUrl().isBlank() ? track.youtubeUrl() : checkpoint.youtubeUrl(),
                    checkpoint.localPath(), checkpoint.status(), checkpoint.errorCode(), checkpoint.returnCode(),
                    checkpoint.attemptRunId(), checkpoint.attempts(), current.published() || track.published(),
                    current.sourceProfile());
            if (!merged.equals(current)) target.putTrack(merged);
        }
    }
}
